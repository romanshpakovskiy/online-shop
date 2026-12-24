package com.example.shop.reconciliation.infrastructure

import com.example.shop.reconciliation.logic.ReconciliationCounters
import com.example.shop.reconciliation.logic.ReconciliationRunStatus
import com.example.shop.reconciliation.logic.ReconciliationRunView
import com.example.shop.reconciliation.logic.ReconciliationTrigger
import com.example.shop.reconciliation.logic.RestoredTopupView
import com.example.shop.shared.JdbcTime
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Водяной знак сверки — одна строка `reconciliation_state`. */
data class ReconciliationStateRow(
    val watermarkUpdatedAt: Instant,
    val watermarkSeq: Long,
)

/** Строка журнала `reconciliation_runs` — модель хранения. */
data class ReconciliationRunRow(
    val id: Long,
    val triggerType: String,
    val status: String,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val scanned: Int,
    val credited: Int,
    val failed: Int,
    val expired: Int,
    val unknown: Int,
    val error: String?,
)

/** Зависшее пополнение в обработке: минимальные поля для проверки у оператора. */
data class StuckTopupRow(
    val id: Long,
    val customerId: String,
    val amountMinor: Long,
    val createdAt: Instant,
)

/** Доступ к журналу сверки, водяному знаку и выборкам восстановленных пополнений. */
@Repository
internal class ReconciliationRepository(private val jdbc: JdbcClient) {

    /** Текущий водяной знак сверки. Строка создаётся миграцией V1. */
    fun readState(): ReconciliationStateRow = jdbc
        .sql("SELECT watermark_updated_at, watermark_seq FROM reconciliation_state WHERE id = 1")
        .query { rs, _ ->
            ReconciliationStateRow(
                watermarkUpdatedAt = JdbcTime.fromDbRequired(rs, "watermark_updated_at"),
                watermarkSeq = rs.getLong("watermark_seq"),
            )
        }
        .single()

    /** Сдвигает водяной знак вперёд: вызывающий уже сравнил новую позицию с прежней. */
    fun updateWatermark(updatedAt: Instant, seq: Long) {
        jdbc
            .sql(
                """
                UPDATE reconciliation_state
                   SET watermark_updated_at = :updated_at,
                       watermark_seq = :seq
                 WHERE id = 1
                """.trimIndent(),
            )
            .param("updated_at", JdbcTime.toDb(updatedAt))
            .param("seq", seq)
            .update()
    }

    /**
     * Помечает ERROR записи RUNNING старше порога (последствия перезапуска посреди цикла)
     * и возвращает их идентификаторы — для журнала и метрики.
     */
    fun markStaleRunsError(olderThan: Instant, now: Instant, error: String): List<Long> = jdbc
        .sql(
            """
            UPDATE reconciliation_runs
               SET status = 'ERROR', finished_at = :finished_at, error = :error
             WHERE status = 'RUNNING' AND started_at < :older_than
            RETURNING id
            """.trimIndent(),
        )
        .param("finished_at", JdbcTime.toDb(now))
        .param("error", error)
        .param("older_than", JdbcTime.toDb(olderThan))
        .query { rs, _ -> rs.getLong("id") }
        .list()

    /** Новая запись RUNNING; возвращает её идентификатор для зачисления и журнала. */
    fun insertRun(trigger: ReconciliationTrigger, startedAt: Instant): Long = jdbc
        .sql(
            """
            INSERT INTO reconciliation_runs (trigger_type, status, started_at)
            VALUES (:trigger_type, 'RUNNING', :started_at)
            RETURNING id
            """.trimIndent(),
        )
        .param("trigger_type", trigger.name)
        .param("started_at", JdbcTime.toDb(startedAt))
        .query { rs, _ -> rs.getLong("id") }
        .single()

    /** Закрывает запись RUNNING: DONE без ошибки или ERROR с текстом причины. */
    fun finishRun(
        id: Long,
        status: ReconciliationRunStatus,
        finishedAt: Instant,
        counters: ReconciliationCounters,
        error: String?,
    ): Boolean = jdbc
        .sql(
            """
            UPDATE reconciliation_runs
               SET status = :status,
                   finished_at = :finished_at,
                   scanned = :scanned,
                   credited = :credited,
                   failed = :failed,
                   expired = :expired,
                   unknown = :unknown,
                   error = :error
             WHERE id = :id AND status = 'RUNNING'
            """.trimIndent(),
        )
        .param("status", status.name)
        .param("finished_at", JdbcTime.toDb(finishedAt))
        .param("scanned", counters.scanned)
        .param("credited", counters.credited)
        .param("failed", counters.failed)
        .param("expired", counters.expired)
        .param("unknown", counters.unknown)
        .param("error", error)
        .param("id", id)
        .update() > 0

    /** Журнал сверки: последние запуски сверху. */
    fun listRuns(limit: Int): List<ReconciliationRunView> = jdbc
        .sql(
            """
            SELECT id, trigger_type, status, started_at, finished_at,
                   scanned, credited, failed, expired, unknown, error
              FROM reconciliation_runs
             ORDER BY started_at DESC, id DESC
             LIMIT :limit
            """.trimIndent(),
        )
        .param("limit", limit)
        .query { rs, _ -> mapRun(rs) }
        .list()

    /** Зависшие пополнения в обработке старше порога; не больше лимита за цикл. */
    fun findStuckTopups(createdBefore: Instant, limit: Int): List<StuckTopupRow> = jdbc
        .sql(
            """
            SELECT id, customer_id, amount_minor, created_at
              FROM topups
             WHERE status = 'PROCESSING' AND created_at < :created_before
             ORDER BY created_at, id
             LIMIT :limit
            """.trimIndent(),
        )
        .param("created_before", JdbcTime.toDb(createdBefore))
        .param("limit", limit)
        .query { rs, _ ->
            StuckTopupRow(
                id = rs.getLong("id"),
                customerId = rs.getString("customer_id"),
                amountMinor = rs.getLong("amount_minor"),
                createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
            )
        }
        .list()

    /**
     * Восстановленные сверкой пополнения за период. Границы периода необязательны:
     * отсутствующая граница заменяется заведомо широкой (эпоха / далёкое будущее),
     * чтобы не передавать NULL-параметр в типизированный запрос.
     */
    fun listRestored(from: Instant, to: Instant): List<RestoredTopupView> = jdbc
        .sql(
            """
            SELECT id, amount_minor, reconciliation_run_id, credited_at
              FROM topups
             WHERE source = 'RECONCILIATION'
               AND reconciliation_run_id IS NOT NULL
               AND credited_at IS NOT NULL
               AND credited_at >= :from_at
               AND credited_at <= :to_at
             ORDER BY credited_at DESC, id DESC
            """.trimIndent(),
        )
        .param("from_at", JdbcTime.toDb(from))
        .param("to_at", JdbcTime.toDb(to))
        .query { rs, _ ->
            RestoredTopupView(
                topupId = rs.getLong("id"),
                amountMinor = rs.getLong("amount_minor"),
                reconciliationRunId = rs.getLong("reconciliation_run_id"),
                creditedAt = JdbcTime.fromDbRequired(rs, "credited_at"),
            )
        }
        .list()

    private fun mapRun(rs: ResultSet): ReconciliationRunView = ReconciliationRunView(
        id = rs.getLong("id"),
        trigger = ReconciliationTrigger.valueOf(rs.getString("trigger_type")),
        status = ReconciliationRunStatus.valueOf(rs.getString("status")),
        startedAt = JdbcTime.fromDbRequired(rs, "started_at"),
        finishedAt = JdbcTime.fromDb(rs, "finished_at"),
        scanned = rs.getInt("scanned"),
        credited = rs.getInt("credited"),
        failed = rs.getInt("failed"),
        expired = rs.getInt("expired"),
        unknown = rs.getInt("unknown"),
        error = rs.getString("error"),
    )
}
