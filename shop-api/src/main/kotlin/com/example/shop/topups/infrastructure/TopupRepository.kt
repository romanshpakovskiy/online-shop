package com.example.shop.topups.infrastructure

import com.example.shop.shared.JdbcTime
import com.example.shop.topups.logic.TopupFailureReason
import com.example.shop.topups.logic.TopupMethod
import com.example.shop.topups.logic.TopupSource
import com.example.shop.topups.logic.TopupStatus
import com.example.shop.topups.logic.TopupView
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionTemplate

/** Строка таблицы `topups` — модель хранения; в API попадает через явное преобразование. */
data class TopupRow(
    val id: Long,
    val customerId: String,
    val idempotencyKey: String,
    val amountMinor: Long,
    val method: TopupMethod,
    val status: TopupStatus,
    val source: TopupSource?,
    val failureReason: TopupFailureReason?,
    val operatorOperationId: String?,
    val reconciliationRunId: Long?,
    val createdAt: Instant,
    val paidAt: Instant?,
    val creditedAt: Instant?,
    val failedAt: Instant?,
)

/** Результат вставки пополнения по ключу идемпотентности: новая строка или уже существующая. */
data class StoredTopup(val row: TopupRow, val created: Boolean)

/** Доступ к таблице `topups`: только явный параметризованный SQL через `JdbcClient`. */
@Repository
internal class TopupRepository(
    private val jdbc: JdbcClient,
    private val transactions: TransactionTemplate,
) {

    /** Есть ли покупатель: создание пополнения без покупателя — 404, а не нарушение FK. */
    fun customerExists(customerId: String): Boolean = jdbc
        .sql("SELECT EXISTS (SELECT 1 FROM customers WHERE id = :customer_id)")
        .param("customer_id", customerId)
        .query(Boolean::class.java)
        .single()

    /**
     * Вставляет пополнение в статусе PROCESSING или возвращает существующее с тем же
     * ключом идемпотентности. Одна транзакция: уникальный индекс `(customer_id, idempotency_key)`
     * решает гонку двух одновременных запросов.
     */
    fun insertIfAbsent(
        customerId: String,
        idempotencyKey: String,
        amountMinor: Long,
        method: TopupMethod,
        now: Instant,
    ): StoredTopup = transactions.execute { _ ->
        val inserted = jdbc
            .sql(
                """
                INSERT INTO topups (customer_id, idempotency_key, amount_minor, method, status, created_at)
                VALUES (:customer_id, :idempotency_key, :amount_minor, :method, 'PROCESSING', :created_at)
                ON CONFLICT (customer_id, idempotency_key) DO NOTHING
                RETURNING $COLUMNS
                """.trimIndent(),
            )
            .param("customer_id", customerId)
            .param("idempotency_key", idempotencyKey)
            .param("amount_minor", amountMinor)
            .param("method", method.name)
            .param("created_at", JdbcTime.toDb(now))
            .query { rs, _ -> mapRow(rs) }
            .optional()
            .orElse(null)
        if (inserted != null) {
            StoredTopup(inserted, created = true)
        } else {
            val existing = findByIdempotencyKey(customerId, idempotencyKey)
                ?: error("Пополнение по ключу $idempotencyKey не найдено после конфликта вставки")
            StoredTopup(existing, created = false)
        }
    }

    /** Повтор запроса с тем же ключом: существующее пополнение покупателя. */
    fun findByIdempotencyKey(customerId: String, idempotencyKey: String): TopupRow? = jdbc
        .sql(
            """
            SELECT $COLUMNS
              FROM topups
             WHERE customer_id = :customer_id AND idempotency_key = :idempotency_key
            """.trimIndent(),
        )
        .param("customer_id", customerId)
        .param("idempotency_key", idempotencyKey)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    /** Пополнение по идентификатору в пределах покупателя (демо-авторизация). */
    fun findByIdAndCustomer(id: Long, customerId: String): TopupRow? = jdbc
        .sql(
            """
            SELECT $COLUMNS
              FROM topups
             WHERE id = :id AND customer_id = :customer_id
            """.trimIndent(),
        )
        .param("id", id)
        .param("customer_id", customerId)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    /** Пополнение по идентификатору — для воркера вебхуков. */
    fun findById(id: Long): TopupRow? = jdbc
        .sql(
            """
            SELECT $COLUMNS
              FROM topups
             WHERE id = :id
            """.trimIndent(),
        )
        .param("id", id)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    /** Запоминает идентификатор операции оператора; повторная запись того же значения безопасна. */
    fun updateOperatorOperationId(id: Long, operationId: String): Unit {
        jdbc
            .sql("UPDATE topups SET operator_operation_id = :operation_id WHERE id = :id")
            .param("operation_id", operationId)
            .param("id", id)
            .update()
    }

    /**
     * Запоминает время оплаты, не перетирая уже записанное; только пока пополнение
     * в обработке. Ноль строк — статус уже изменился параллельно.
     */
    fun updatePaidAtIfProcessing(id: Long, paidAt: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE topups
               SET paid_at = COALESCE(paid_at, :paid_at)
             WHERE id = :id AND status = 'PROCESSING'
            """.trimIndent(),
        )
        .param("paid_at", JdbcTime.toDb(paidAt))
        .param("id", id)
        .update() > 0

    /**
     * Отказ оператора: PROCESSING → FAILED условным UPDATE (docs/architecture.md, §4).
     * Ноль строк — пополнение уже зачислено или уже провалено, баланс не трогаем.
     */
    fun markFailedIfProcessing(id: Long, reason: TopupFailureReason, at: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE topups
               SET status = 'FAILED', failure_reason = :failure_reason, failed_at = :failed_at
             WHERE id = :id AND status = 'PROCESSING'
            """.trimIndent(),
        )
        .param("failure_reason", reason.name)
        .param("failed_at", JdbcTime.toDb(at))
        .param("id", id)
        .update() > 0

    private fun mapRow(rs: ResultSet): TopupRow = TopupRow(
        id = rs.getLong("id"),
        customerId = rs.getString("customer_id"),
        idempotencyKey = rs.getString("idempotency_key"),
        amountMinor = rs.getLong("amount_minor"),
        method = TopupMethod.valueOf(rs.getString("method")),
        status = TopupStatus.valueOf(rs.getString("status")),
        source = rs.getString("source")?.let(TopupSource::valueOf),
        failureReason = rs.getString("failure_reason")?.let(TopupFailureReason::valueOf),
        operatorOperationId = rs.getString("operator_operation_id"),
        reconciliationRunId = rs.getObject("reconciliation_run_id")?.let { (it as Number).toLong() },
        createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
        paidAt = JdbcTime.fromDb(rs, "paid_at"),
        creditedAt = JdbcTime.fromDb(rs, "credited_at"),
        failedAt = JdbcTime.fromDb(rs, "failed_at"),
    )

    private companion object {
        const val COLUMNS =
            "id, customer_id, idempotency_key, amount_minor, method, status, source, failure_reason, " +
                "operator_operation_id, reconciliation_run_id, created_at, paid_at, credited_at, failed_at"
    }
}

/** Явное преобразование модели хранения в модель логики. */
internal fun TopupRow.toView(): TopupView = TopupView(
    id = id,
    customerId = customerId,
    amountMinor = amountMinor,
    method = method,
    status = status,
    source = source,
    failureReason = failureReason,
    reconciliationRunId = reconciliationRunId,
    createdAt = createdAt,
    paidAt = paidAt,
    creditedAt = creditedAt,
    failedAt = failedAt,
)
