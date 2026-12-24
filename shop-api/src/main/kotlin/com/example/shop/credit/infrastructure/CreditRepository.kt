package com.example.shop.credit.infrastructure

import com.example.shop.shared.JdbcTime
import com.example.shop.topups.logic.TopupSource
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Данные пополнения, нужные проводке: покупатель и сумма. */
data class CreditTarget(val customerId: String, val amountMinor: Long)

/**
 * SQL зачисления пополнения (docs/architecture.md, §6): условный переход статуса,
 * изменение счёта и проводка леджера. Вызывается только из `TopupCreditor`
 * в одной транзакции.
 */
@Repository
internal class CreditRepository(private val jdbc: JdbcClient) {

    /**
     * Переход в CREDITED: условие `status <> 'CREDITED'` вместо `status = 'PROCESSING'`,
     * поэтому поздний успех зачисляется и после «Не прошло». При позднем успехе причина
     * отказа и время отказа очищаются, чтобы «билет» не показывал отказ у зачисленного.
     * Ноль строк — пополнение уже зачислено (или его нет).
     */
    fun creditIfNotCredited(
        topupId: Long,
        source: TopupSource,
        reconciliationRunId: Long?,
        at: Instant,
    ): CreditTarget? = jdbc
        .sql(
            """
            UPDATE topups
               SET status = 'CREDITED',
                   source = :source,
                   credited_at = :credited_at,
                   reconciliation_run_id = CAST(:reconciliation_run_id AS BIGINT),
                   failure_reason = NULL,
                   failed_at = NULL
             WHERE id = :id AND status <> 'CREDITED'
            RETURNING customer_id, amount_minor
            """.trimIndent(),
        )
        .param("source", source.name)
        .param("credited_at", JdbcTime.toDb(at))
        .param("reconciliation_run_id", reconciliationRunId)
        .param("id", topupId)
        .query { rs, _ ->
            CreditTarget(
                customerId = rs.getString("customer_id"),
                amountMinor = rs.getLong("amount_minor"),
            )
        }
        .optional()
        .orElse(null)

    /** Текущий статус пополнения — чтобы отличить «уже зачислено» от «не найдено». */
    fun findStatus(topupId: Long): String? = jdbc
        .sql("SELECT status FROM topups WHERE id = :id")
        .param("id", topupId)
        .query(String::class.java)
        .optional()
        .orElse(null)

    /** Увеличивает баланс покупателя и возвращает остаток после зачисления. */
    fun addToBalance(customerId: String, amountMinor: Long): Long? = jdbc
        .sql(
            """
            UPDATE accounts
               SET balance_minor = balance_minor + :amount_minor
             WHERE customer_id = :customer_id
            RETURNING balance_minor
            """.trimIndent(),
        )
        .param("amount_minor", amountMinor)
        .param("customer_id", customerId)
        .query(Long::class.java)
        .optional()
        .orElse(null)

    /** Проводка леджера с остатком после операции (ADR-0002). */
    fun insertLedgerEntry(
        customerId: String,
        topupId: Long,
        amountMinor: Long,
        balanceAfterMinor: Long,
        at: Instant,
    ) {
        jdbc
            .sql(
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
            .param("created_at", JdbcTime.toDb(at))
            .update()
    }
}
