package com.example.shop.support

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** Общие подготовки данных для тестов заказов, оплаты и истории (T-08). */
abstract class OrderHistoryTestSupport : IntegrationTestBase() {

    /**
     * Покупатель с доступным балансом, согласованным с леджером: зачисленное пополнение
     * и проводка TOPUP дают одинаковый остаток счёта и сумму леджера.
     */
    protected fun fundCustomer(customerId: String, amountMinor: Long) {
        insertCustomer(customerId, name = customerId, initials = "Т", balanceMinor = amountMinor)
        val topupId = insertTopup(customerId, "fund-$customerId", amountMinor, "CREDITED")
        jdbc.sql("UPDATE topups SET source = 'WEBHOOK' WHERE id = :id")
            .param("id", topupId)
            .update()
        insertTopupLedger(customerId, topupId, amountMinor, amountMinor, Instant.now())
    }

    /** Проводка леджера по пополнению; остаток после зачисления передаёт тест. */
    protected fun insertTopupLedger(
        customerId: String,
        topupId: Long,
        amountMinor: Long,
        balanceAfterMinor: Long,
        at: Instant,
    ) {
        jdbc.sql(
            """
            INSERT INTO ledger_entries (customer_id, entry_type, topup_id, amount_minor,
                                        balance_after_minor, created_at)
            VALUES (:customer_id, 'TOPUP', :topup_id, :amount_minor, :balance_after_minor, :created_at)
            """.trimIndent(),
        )
            .param("customer_id", customerId)
            .param("topup_id", topupId)
            .param("amount_minor", amountMinor)
            .param("balance_after_minor", balanceAfterMinor)
            .param("created_at", dbTime(at))
            .update()
    }

    /** Заказ покупателя с одной позицией на всю сумму; для PAID нужен `paidAt`. */
    protected fun insertOrder(
        customerId: String,
        totalMinor: Long,
        status: String = "NEW",
        createdAt: Instant = Instant.now(),
        paidAt: Instant? = null,
    ): Long {
        val paid = if (status == "PAID") paidAt ?: createdAt else null
        return jdbc.sql(
            """
            INSERT INTO orders (customer_id, status, total_minor, items, created_at, paid_at)
            VALUES (:customer_id, :status, :total_minor, CAST(:items AS JSONB), :created_at, :paid_at)
            RETURNING id
            """.trimIndent(),
        )
            .param("customer_id", customerId)
            .param("status", status)
            .param("total_minor", totalMinor)
            .param("items", """[{"title":"Товар","amount_minor":$totalMinor}]""")
            .param("created_at", dbTime(createdAt))
            .param("paid_at", dbTime(paid))
            .query(Long::class.java)
            .single()
    }

    /** Запуск сверки, на который ссылается восстановленное пополнение. */
    protected fun insertReconciliationRun(startedAt: Instant): Long = jdbc.sql(
        """
        INSERT INTO reconciliation_runs (trigger_type, status, started_at, finished_at,
                                         scanned, credited, failed, expired, unknown)
        VALUES ('SCHEDULED', 'DONE', :started_at, :finished_at, 1, 1, 0, 0, 0)
        RETURNING id
        """.trimIndent(),
    )
        .param("started_at", dbTime(startedAt))
        .param("finished_at", dbTime(startedAt))
        .query(Long::class.java)
        .single()

    /** Пополнение, восстановленное сверкой: `source = RECONCILIATION` и номер цикла. */
    protected fun insertRestoredTopup(
        customerId: String,
        amountMinor: Long,
        runId: Long,
        createdAt: Instant,
        creditedAt: Instant,
    ): Long = jdbc.sql(
        """
        INSERT INTO topups (customer_id, idempotency_key, amount_minor, method, status, source,
                            reconciliation_run_id, created_at, paid_at, credited_at)
        VALUES (:customer_id, :idempotency_key, :amount_minor, 'CARD', 'CREDITED', 'RECONCILIATION',
                :run_id, :created_at, :created_at, :credited_at)
        RETURNING id
        """.trimIndent(),
    )
        .param("customer_id", customerId)
        .param("idempotency_key", "restored-${UUID.randomUUID()}")
        .param("amount_minor", amountMinor)
        .param("run_id", runId)
        .param("created_at", dbTime(createdAt))
        .param("credited_at", dbTime(creditedAt))
        .query(Long::class.java)
        .single()

    /** Граница JDBC для timestamptz: pgjdbc принимает OffsetDateTime в UTC. */
    protected fun dbTime(instant: Instant?): OffsetDateTime? =
        instant?.let { OffsetDateTime.ofInstant(it, ZoneOffset.UTC) }
}
