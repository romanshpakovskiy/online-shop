package com.example.shop.webhook.infrastructure

import com.example.shop.shared.JdbcTime
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Строка inbox вебхуков (`webhook_events`) — модель хранения. */
data class WebhookEventRow(
    val id: Long,
    val operatorEventId: String,
    val eventType: String,
    val operationId: String,
    val reference: String,
    val body: String,
    val status: String,
    val attempts: Int,
    val result: String?,
    val nextAttemptAt: Instant,
    val receivedAt: Instant,
    val processedAt: Instant?,
)

/** Итог записи неудачной попытки: новая попытка или DEAD. */
data class FailureMark(val attempts: Int, val status: String)

/** Доступ к inbox вебхуков: приём, забор `FOR UPDATE SKIP LOCKED`, отметки исхода. */
@Repository
internal class WebhookInboxRepository(private val jdbc: JdbcClient) {

    /**
     * Приём события: дубль по `operator_event_id` отбрасывается самим уникальным индексом
     * (ADR-0001). Возвращает true, если строка вставлена впервые.
     */
    fun insertIfAbsent(
        operatorEventId: String,
        eventType: String,
        operationId: String,
        reference: String,
        body: String,
    ): Boolean = jdbc
        .sql(
            """
            INSERT INTO webhook_events (operator_event_id, event_type, operation_id, reference, body)
            VALUES (:operator_event_id, :event_type, :operation_id, :reference, :body)
            ON CONFLICT (operator_event_id) DO NOTHING
            """.trimIndent(),
        )
        .param("operator_event_id", operatorEventId)
        .param("event_type", eventType)
        .param("operation_id", operationId)
        .param("reference", reference)
        .param("body", body)
        .update() > 0

    /**
     * Ближайшее готовое к обработке событие под блокировкой строки с пропуском занятых:
     * два воркера не возьмут одно событие. Блокировка живёт до конца транзакции обработки,
     * поэтому падение процесса просто снимает её и событие остаётся в очереди.
     */
    fun lockNextDue(now: Instant): WebhookEventRow? = jdbc
        .sql(
            """
            SELECT $COLUMNS
              FROM webhook_events
             WHERE processed_at IS NULL AND status = 'QUEUED' AND next_attempt_at <= :now
             ORDER BY next_attempt_at, id
             LIMIT 1
               FOR UPDATE SKIP LOCKED
            """.trimIndent(),
        )
        .param("now", JdbcTime.toDb(now))
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    /** Сколько событий ждут обработки: для метрики `webhook_inbox_pending`. */
    fun countPending(): Long = jdbc
        .sql(
            """
            SELECT COUNT(*)
              FROM webhook_events
             WHERE processed_at IS NULL AND status = 'QUEUED'
            """.trimIndent(),
        )
        .query(Long::class.java)
        .single()

    /** Время самого старого ожидающего события: для метрики возраста очереди. */
    fun oldestPendingReceivedAt(): Instant? = jdbc
        .sql(
            """
            SELECT MIN(received_at) AS oldest
              FROM webhook_events
             WHERE processed_at IS NULL AND status = 'QUEUED'
            """.trimIndent(),
        )
        .query { rs, _ -> JdbcTime.fromDb(rs, "oldest") }
        .single()

    /** Успешная обработка (включая «уже зачислено» и неизвестную операцию): событие закрыто. */
    fun markProcessed(id: Long, result: String, at: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE webhook_events
               SET processed_at = :processed_at, result = :result
             WHERE id = :id AND processed_at IS NULL
            """.trimIndent(),
        )
        .param("processed_at", JdbcTime.toDb(at))
        .param("result", result)
        .param("id", id)
        .update() > 0

    /**
     * Неудачная попытка: attempts + 1, пауза до повтора; после `maxAttempts` — DEAD.
     * Вызывается вне транзакции обработки (она уже откатилась).
     */
    fun recordFailure(
        id: Long,
        expectedAttempts: Int,
        nextAttemptAt: Instant,
        maxAttempts: Int,
    ): FailureMark? = jdbc
        .sql(
            """
            UPDATE webhook_events
               SET attempts = attempts + 1,
                   next_attempt_at = :next_attempt_at,
                   status = CASE WHEN attempts + 1 >= :max_attempts THEN 'DEAD' ELSE status END
             WHERE id = :id AND processed_at IS NULL AND status = 'QUEUED'
               AND attempts = :expected_attempts
            RETURNING attempts, status
            """.trimIndent(),
        )
        .param("next_attempt_at", JdbcTime.toDb(nextAttemptAt))
        .param("max_attempts", maxAttempts)
        .param("expected_attempts", expectedAttempts)
        .param("id", id)
        .query { rs, _ -> FailureMark(attempts = rs.getInt("attempts"), status = rs.getString("status")) }
        .optional()
        .orElse(null)

    private fun mapRow(rs: ResultSet): WebhookEventRow = WebhookEventRow(
        id = rs.getLong("id"),
        operatorEventId = rs.getString("operator_event_id"),
        eventType = rs.getString("event_type"),
        operationId = rs.getString("operation_id"),
        reference = rs.getString("reference"),
        body = rs.getString("body"),
        status = rs.getString("status"),
        attempts = rs.getInt("attempts"),
        result = rs.getString("result"),
        nextAttemptAt = JdbcTime.fromDbRequired(rs, "next_attempt_at"),
        receivedAt = JdbcTime.fromDbRequired(rs, "received_at"),
        processedAt = JdbcTime.fromDb(rs, "processed_at"),
    )

    private companion object {
        const val COLUMNS =
            "id, operator_event_id, event_type, operation_id, reference, body, status, " +
                "attempts, result, next_attempt_at, received_at, processed_at"
    }
}
