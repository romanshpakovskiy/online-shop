package com.example.shop.history.infrastructure

import com.example.shop.history.logic.HistoryCursor
import com.example.shop.history.logic.HistoryStatus
import com.example.shop.history.logic.HistoryType
import com.example.shop.shared.JdbcTime
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Строка истории: пополнение или попытка оплаты заказа с остатком из леджера. */
data class HistoryRow(
    val type: HistoryType,
    val refId: Long,
    val topupId: Long?,
    val orderId: Long?,
    val method: String?,
    val status: HistoryStatus,
    val amountMinor: Long,
    val source: String?,
    val occurredAt: Instant,
    val creditedAt: Instant?,
    val reconciliationRunId: Long?,
    val balanceAfterMinor: Long?,
)

/** Сводка истории: доступно, в обработке, восстановлено сверкой за 30 дней. */
data class HistorySummaryRow(
    val availableMinor: Long,
    val pendingMinor: Long,
    val restoredCount: Long,
    val restoredAmountMinor: Long,
)

/** Чтение истории покупателя одним UNION по пополнениям и оплатам заказов. */
@Repository
internal class HistoryRepository(private val jdbc: JdbcClient) {

    /** Есть ли покупатель: история без покупателя — 404, а не пустая страница. */
    fun customerExists(customerId: String): Boolean = jdbc
        .sql("SELECT EXISTS (SELECT 1 FROM customers WHERE id = :customer_id)")
        .param("customer_id", customerId)
        .query(Boolean::class.java)
        .single()

    /** Три цифры истории. `restored_30d` — пополнения, восстановленные сверкой за 30 дней. */
    fun findSummary(customerId: String): HistorySummaryRow = jdbc
        .sql(
            """
            SELECT
                COALESCE((
                    SELECT a.balance_minor
                      FROM accounts a
                     WHERE a.customer_id = :customer_id
                ), 0) AS available_minor,
                COALESCE((
                    SELECT SUM(t.amount_minor)
                      FROM topups t
                     WHERE t.customer_id = :customer_id AND t.status = 'PROCESSING'
                ), 0) AS pending_minor,
                COALESCE((
                    SELECT COUNT(*)
                      FROM topups t
                     WHERE t.customer_id = :customer_id
                       AND t.source = 'RECONCILIATION'
                       AND t.status = 'CREDITED'
                       AND t.credited_at >= now() - INTERVAL '30 days'
                ), 0) AS restored_count,
                COALESCE((
                    SELECT SUM(t.amount_minor)
                      FROM topups t
                     WHERE t.customer_id = :customer_id
                       AND t.source = 'RECONCILIATION'
                       AND t.status = 'CREDITED'
                       AND t.credited_at >= now() - INTERVAL '30 days'
                ), 0) AS restored_amount_minor
            """.trimIndent(),
        )
        .param("customer_id", customerId)
        .query { rs, _ ->
            HistorySummaryRow(
                availableMinor = rs.getLong("available_minor"),
                pendingMinor = rs.getLong("pending_minor"),
                restoredCount = rs.getLong("restored_count"),
                restoredAmountMinor = rs.getLong("restored_amount_minor"),
            )
        }
        .single()

    /**
     * Страница операций новыми сверху: фильтры `type`, `from`, `to` и keyset-курсор
     * по `(occurred_at, type, ref_id)`. Возвращает до `limit` строк; вызывающий код
     * запрашивает на одну больше, чтобы узнать о следующей странице.
     */
    @Suppress("LongParameterList") // параметры — явные фильтры запроса истории
    fun listPage(
        customerId: String,
        type: HistoryType?,
        from: Instant?,
        to: Instant?,
        cursor: HistoryCursor?,
        limit: Int,
    ): List<HistoryRow> = jdbc
        .sql(PAGE_SQL)
        .param("customer_id", customerId)
        .param("type_filter", type?.name)
        .param("from_at", from?.let { JdbcTime.toDb(it) })
        .param("to_at", to?.let { JdbcTime.toDb(it) })
        .param("cursor_at", cursor?.occurredAt?.let { JdbcTime.toDb(it) })
        .param("cursor_type", cursor?.type?.name)
        .param("cursor_id", cursor?.refId)
        .param("limit", limit)
        .query { rs, _ -> mapRow(rs) }
        .list()

    private fun mapRow(rs: ResultSet): HistoryRow = HistoryRow(
        type = HistoryType.valueOf(rs.getString("type")),
        refId = rs.getLong("ref_id"),
        topupId = nullableLong(rs, "topup_id"),
        orderId = nullableLong(rs, "order_id"),
        method = rs.getString("method"),
        status = HistoryStatus.valueOf(rs.getString("status")),
        amountMinor = rs.getLong("amount_minor"),
        source = rs.getString("source"),
        occurredAt = JdbcTime.fromDbRequired(rs, "occurred_at"),
        creditedAt = JdbcTime.fromDb(rs, "credited_at"),
        reconciliationRunId = nullableLong(rs, "reconciliation_run_id"),
        balanceAfterMinor = nullableLong(rs, "balance_after_minor"),
    )

    private fun nullableLong(rs: ResultSet, column: String): Long? =
        rs.getObject(column)?.let { (it as Number).toLong() }

    private companion object {
        val PAGE_SQL = """
            SELECT h.type, h.ref_id, h.topup_id, h.order_id, h.method, h.status,
                   h.amount_minor, h.source, h.occurred_at, h.credited_at,
                   h.reconciliation_run_id, l.balance_after_minor
              FROM (
                  SELECT 'TOPUP'::text AS type,
                         t.id AS ref_id,
                         t.customer_id AS customer_id,
                         t.id AS topup_id,
                         NULL::bigint AS order_id,
                         t.method AS method,
                         t.status AS status,
                         t.amount_minor AS amount_minor,
                         t.source AS source,
                         t.created_at AS occurred_at,
                         t.credited_at AS credited_at,
                         t.reconciliation_run_id AS reconciliation_run_id
                    FROM topups t
                   WHERE t.customer_id = :customer_id
                  UNION ALL
                  SELECT 'ORDER_PAYMENT'::text AS type,
                         p.id AS ref_id,
                         p.customer_id AS customer_id,
                         NULL::bigint AS topup_id,
                         p.order_id AS order_id,
                         NULL::text AS method,
                         p.status AS status,
                         p.amount_minor AS amount_minor,
                         NULL::text AS source,
                         p.created_at AS occurred_at,
                         NULL::timestamptz AS credited_at,
                         NULL::bigint AS reconciliation_run_id
                    FROM payments p
                   WHERE p.customer_id = :customer_id
              ) h
              LEFT JOIN ledger_entries l
                ON l.customer_id = h.customer_id
               AND (
                    (h.type = 'TOPUP' AND l.entry_type = 'TOPUP' AND l.topup_id = h.ref_id)
                 OR (h.type = 'ORDER_PAYMENT' AND l.entry_type = 'ORDER_PAYMENT' AND l.payment_id = h.ref_id)
               )
             WHERE (CAST(:type_filter AS TEXT) IS NULL OR h.type = CAST(:type_filter AS TEXT))
               AND (CAST(:from_at AS TIMESTAMPTZ) IS NULL OR h.occurred_at >= CAST(:from_at AS TIMESTAMPTZ))
               AND (CAST(:to_at AS TIMESTAMPTZ) IS NULL OR h.occurred_at <= CAST(:to_at AS TIMESTAMPTZ))
               AND (
                    CAST(:cursor_at AS TIMESTAMPTZ) IS NULL
                    OR (h.occurred_at, h.type, h.ref_id) < (
                        CAST(:cursor_at AS TIMESTAMPTZ),
                        CAST(:cursor_type AS TEXT),
                        CAST(:cursor_id AS BIGINT)
                    )
               )
             ORDER BY h.occurred_at DESC, h.type DESC, h.ref_id DESC
             LIMIT :limit
        """.trimIndent()
    }
}
