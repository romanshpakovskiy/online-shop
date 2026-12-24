package com.example.shop.payments.infrastructure

import com.example.shop.payments.logic.PaymentStatus
import com.example.shop.shared.JdbcTime
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Строка таблицы `payments` — модель хранения; в API попадает через явное преобразование. */
data class PaymentRow(
    val id: Long,
    val orderId: Long,
    val customerId: String,
    val idempotencyKey: String,
    val amountMinor: Long,
    val status: PaymentStatus,
    val createdAt: Instant,
)

/**
 * SQL оплаты заказа (docs/architecture.md, §6, ADR-0002): условное списание счёта,
 * попытка оплаты и проводка леджера. Вызывается из `PaymentService` в одной транзакции.
 */
@Repository
internal class PaymentRepository(private val jdbc: JdbcClient) {

    /** Сохранённый результат по ключу идемпотентности покупателя. */
    fun findByIdempotencyKey(customerId: String, idempotencyKey: String): PaymentRow? = jdbc
        .sql(
            """
            SELECT id, order_id, customer_id, idempotency_key, amount_minor, status, created_at
              FROM payments
             WHERE customer_id = :customer_id AND idempotency_key = :idempotency_key
            """.trimIndent(),
        )
        .param("customer_id", customerId)
        .param("idempotency_key", idempotencyKey)
        .query { rs, _ ->
            PaymentRow(
                id = rs.getLong("id"),
                orderId = rs.getLong("order_id"),
                customerId = rs.getString("customer_id"),
                idempotencyKey = rs.getString("idempotency_key"),
                amountMinor = rs.getLong("amount_minor"),
                status = PaymentStatus.valueOf(rs.getString("status")),
                createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
            )
        }
        .optional()
        .orElse(null)

    /**
     * Условное списание: строка счёта остаётся неизменной, если доступного баланса
     * недостаточно (суммы в обработке в `accounts` не входят). Возвращает остаток
     * после списания или null — недостаточно средств.
     */
    fun debitIfSufficient(customerId: String, amountMinor: Long): Long? = jdbc
        .sql(
            """
            UPDATE accounts
               SET balance_minor = balance_minor - :amount_minor
             WHERE customer_id = :customer_id AND balance_minor >= :amount_minor
            RETURNING balance_minor
            """.trimIndent(),
        )
        .param("amount_minor", amountMinor)
        .param("customer_id", customerId)
        .query(Long::class.java)
        .optional()
        .orElse(null)

    /** Доступный баланс покупателя; счёта может не быть — читается как нулевой. */
    fun currentBalance(customerId: String): Long? = jdbc
        .sql("SELECT balance_minor FROM accounts WHERE customer_id = :customer_id")
        .param("customer_id", customerId)
        .query(Long::class.java)
        .optional()
        .orElse(null)

    /**
     * Вставляет попытку оплаты. Ограничения базы ловят гонку ключа идемпотентности
     * и повторную успешную оплату заказа; исключение откатывает транзакцию целиком.
     */
    @Suppress("LongParameterList") // параметры — поля строки payments, передаются явно
    fun insertPayment(
        orderId: Long,
        customerId: String,
        idempotencyKey: String,
        amountMinor: Long,
        status: PaymentStatus,
        createdAt: Instant,
    ): Long = jdbc
        .sql(
            """
            INSERT INTO payments (order_id, customer_id, idempotency_key, amount_minor, status, created_at)
            VALUES (:order_id, :customer_id, :idempotency_key, :amount_minor, :status, :created_at)
            RETURNING id
            """.trimIndent(),
        )
        .param("order_id", orderId)
        .param("customer_id", customerId)
        .param("idempotency_key", idempotencyKey)
        .param("amount_minor", amountMinor)
        .param("status", status.name)
        .param("created_at", JdbcTime.toDb(createdAt))
        .query(Long::class.java)
        .single()

    /** Проводка леджера по успешной оплате: сумма со знаком минус, остаток из `RETURNING` счёта. */
    fun insertLedgerEntry(
        customerId: String,
        paymentId: Long,
        amountMinor: Long,
        balanceAfterMinor: Long,
        at: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO ledger_entries (customer_id, entry_type, payment_id, amount_minor,
                                            balance_after_minor, created_at)
                VALUES (:customer_id, 'ORDER_PAYMENT', :payment_id, :amount_minor,
                        :balance_after_minor, :created_at)
                """.trimIndent(),
            )
            .param("customer_id", customerId)
            .param("payment_id", paymentId)
            .param("amount_minor", amountMinor)
            .param("balance_after_minor", balanceAfterMinor)
            .param("created_at", JdbcTime.toDb(at))
            .update()
    }
}
