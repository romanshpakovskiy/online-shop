package com.example.operatormock.payments.infrastructure

import com.example.operatormock.payments.PaymentStatus
import com.example.operatormock.shared.JdbcTime
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Доступ к таблице payments: только явный параметризованный SQL (AGENTS.md «Доступ к данным»). */
@Repository
class PaymentRepository(private val jdbc: JdbcClient) {

    /** Регистрирует платёж; при повторной ссылке не меняет ничего. Возвращает true, если вставка состоялась. */
    fun insertIfAbsent(reference: String, amountMinor: Long, method: String): Boolean = jdbc
        .sql(
            """
            INSERT INTO payments (merchant_reference, amount_minor, method)
            VALUES (:reference, :amount_minor, :method)
            ON CONFLICT (merchant_reference) DO NOTHING
            """.trimIndent(),
        )
        .param("reference", reference)
        .param("amount_minor", amountMinor)
        .param("method", method)
        .update() > 0

    fun findByReference(reference: String): PaymentRow? = jdbc
        .sql(
            """
            SELECT ${COLUMNS}
              FROM payments
             WHERE merchant_reference = :reference
            """.trimIndent(),
        )
        .param("reference", reference)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    fun findById(id: UUID): PaymentRow? = jdbc
        .sql(
            """
            SELECT ${COLUMNS}
              FROM payments
             WHERE id = :id
            """.trimIndent(),
        )
        .param("id", id)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    /** Платежи AUTHORIZED, время подтверждения которых вышло — работа сканера. */
    fun findDueForCompletion(now: Instant, limit: Int): List<PaymentRow> = jdbc
        .sql(
            """
            SELECT ${COLUMNS}
              FROM payments
             WHERE status = 'AUTHORIZED' AND confirm_due_at <= :now
             ORDER BY confirm_due_at
             LIMIT :limit
            """.trimIndent(),
        )
        .param("now", JdbcTime.toDb(now))
        .param("limit", limit)
        .query { rs, _ -> mapRow(rs) }
        .list()

    /** Подтверждение покупателя: PENDING → AUTHORIZED, ставит срок доведения сканером. */
    fun authorizeIfPending(reference: String, authorizedAt: Instant, confirmDueAt: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE payments
               SET status = 'AUTHORIZED', authorized_at = :authorized_at,
                   confirm_due_at = :confirm_due_at, updated_at = :updated_at
             WHERE merchant_reference = :reference AND status = 'PENDING'
            """.trimIndent(),
        )
        .param("authorized_at", JdbcTime.toDb(authorizedAt))
        .param("confirm_due_at", JdbcTime.toDb(confirmDueAt))
        .param("updated_at", JdbcTime.toDb(authorizedAt))
        .param("reference", reference)
        .update() > 0

    /** Административный отказ (T-06): активный платёж PENDING или AUTHORIZED → FAILED. */
    fun failIfActive(reference: String, failedAt: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE payments
               SET status = 'FAILED', completed_at = :failed_at, updated_at = :failed_at
             WHERE merchant_reference = :reference AND status IN ('PENDING', 'AUTHORIZED')
            """.trimIndent(),
        )
        .param("failed_at", JdbcTime.toDb(failedAt))
        .param("reference", reference)
        .update() > 0

    /**
     * Доведение до конечного состояния — только условным UPDATE: переживает
     * перезапуск и не допускает второй переход (AGENTS.md «Транзакции»).
     */
    fun completeIfAuthorized(id: UUID, outcome: PaymentStatus, completedAt: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE payments
               SET status = :outcome, completed_at = :completed_at, updated_at = :updated_at
             WHERE id = :id AND status = 'AUTHORIZED'
            """.trimIndent(),
        )
        .param("outcome", outcome.name)
        .param("completed_at", JdbcTime.toDb(completedAt))
        .param("updated_at", JdbcTime.toDb(completedAt))
        .param("id", id)
        .update() > 0

    private fun mapRow(rs: ResultSet): PaymentRow = PaymentRow(
        id = rs.getObject("id", UUID::class.java),
        merchantReference = rs.getString("merchant_reference"),
        seq = rs.getLong("seq"),
        amountMinor = rs.getLong("amount_minor"),
        method = rs.getString("method"),
        status = PaymentStatus.valueOf(rs.getString("status")),
        confirmDueAt = JdbcTime.fromDb(rs, "confirm_due_at"),
        createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
        authorizedAt = JdbcTime.fromDb(rs, "authorized_at"),
        completedAt = JdbcTime.fromDb(rs, "completed_at"),
        updatedAt = JdbcTime.fromDbRequired(rs, "updated_at"),
    )

    private companion object {
        const val COLUMNS =
            "id, merchant_reference, seq, amount_minor, method, status, " +
                "confirm_due_at, created_at, authorized_at, completed_at, updated_at"
    }
}
