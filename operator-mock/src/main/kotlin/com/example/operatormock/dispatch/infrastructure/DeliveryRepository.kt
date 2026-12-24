package com.example.operatormock.dispatch.infrastructure

import com.example.operatormock.shared.JdbcTime
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionTemplate

/**
 * Доступ к таблице deliveries: постановка в очередь, забор партий
 * `FOR UPDATE SKIP LOCKED` и запись исхода попытки — только явный
 * параметризованный SQL (AGENTS.md «Доступ к данным»).
 */
@Repository
class DeliveryRepository(
    private val jdbc: JdbcClient,
    private val transactions: TransactionTemplate,
) {

    /**
     * Ставит доставку в очередь; выполняется в транзакции вызывающего (переход платежа).
     * status = DROPPED — потеря по режиму webhook_drop: строка остаётся в базе,
     * но диспетчер её не заберёт и повтора не будет.
     */
    fun insert(delivery: NewDelivery) {
        jdbc
            .sql(
                """
                INSERT INTO deliveries (
                    event_id, operation_id, reference, event_type, payload, status,
                    next_attempt_at, created_at, updated_at
                )
                VALUES (
                    :event_id, :operation_id, :reference, :event_type, :payload, :status,
                    :next_attempt_at, :created_at, :created_at
                )
                """.trimIndent(),
            )
            .param("event_id", delivery.eventId)
            .param("operation_id", delivery.operationId)
            .param("reference", delivery.reference)
            .param("event_type", delivery.eventType)
            .param("payload", delivery.payload)
            .param("status", delivery.status.name)
            .param("next_attempt_at", JdbcTime.toDb(delivery.nextAttemptAt))
            .param("created_at", JdbcTime.toDb(delivery.createdAt))
            .update()
    }

    /** Страница очереди доставок для административного просмотра; порядок — постановки. */
    fun findPage(status: DeliveryStatus?, limit: Int, offset: Int): List<DeliveryRow> {
        val sql = buildString {
            appendLine("SELECT $COLUMNS FROM deliveries")
            if (status != null) {
                appendLine(" WHERE status = :status")
            }
            appendLine(" ORDER BY created_at, id")
            appendLine(" LIMIT :limit OFFSET :offset")
        }
        val statement = jdbc.sql(sql.trimIndent())
            .param("limit", limit)
            .param("offset", offset)
        val filtered = status?.let { statement.param("status", it.name) } ?: statement
        return filtered.query { rs, _ -> mapRow(rs) }.list()
    }

    /** FLUSH: сделать все ожидающие доставки немедленно созревшими; возвращает их число. */
    fun makeQueuedDue(now: Instant): Int = jdbc
        .sql(
            """
            UPDATE deliveries
               SET next_attempt_at = :now, updated_at = :now
             WHERE status = 'QUEUED' AND next_attempt_at > :now
            """.trimIndent(),
        )
        .param("now", JdbcTime.toDb(now))
        .update()

    /**
     * Забирает партию дозревших QUEUED-доставок и отодвигает их next_attempt_at
     * на аренду, чтобы параллельный забор и перезапуск не взяли то же задание
     * дважды. Одна транзакция: SELECT FOR UPDATE SKIP LOCKED + аренда.
     */
    fun claimBatch(limit: Int, lease: Duration): List<DeliveryRow> = transactions.execute { _ ->
        val rows = jdbc
            .sql(
                """
                SELECT ${COLUMNS}
                  FROM deliveries
                 WHERE status = 'QUEUED' AND next_attempt_at <= :now
                 ORDER BY next_attempt_at
                 LIMIT :limit
                   FOR UPDATE SKIP LOCKED
                """.trimIndent(),
            )
            .param("now", JdbcTime.toDb(Instant.now()))
            .param("limit", limit)
            .query { rs, _ -> mapRow(rs) }
            .list()
        if (rows.isEmpty()) {
            emptyList<DeliveryRow>()
        } else {
            jdbc
                .sql(
                    """
                    UPDATE deliveries
                       SET next_attempt_at = :leased_until, updated_at = :updated_at
                     WHERE id IN (:ids)
                    """.trimIndent(),
                )
                .param("leased_until", JdbcTime.toDb(Instant.now().plus(lease)))
                .param("updated_at", JdbcTime.toDb(Instant.now()))
                .param("ids", rows.map { it.id })
                .update()
            rows
        }
    }

    /** Успешная попытка: 2xx от магазина; attempts — число выполненных попыток. */
    fun markDelivered(id: UUID, attempts: Int, at: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE deliveries
               SET status = 'DELIVERED', attempts = :attempts, updated_at = :updated_at
             WHERE id = :id AND status = 'QUEUED'
            """.trimIndent(),
        )
        .param("attempts", attempts)
        .param("updated_at", JdbcTime.toDb(at))
        .param("id", id)
        .update() > 0

    /** Неудачная попытка: считаем её и планируем повтор с нарастающей паузой. */
    fun markRetry(id: UUID, attempts: Int, nextAttemptAt: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE deliveries
               SET attempts = :attempts, next_attempt_at = :next_attempt_at, updated_at = :updated_at
             WHERE id = :id AND status = 'QUEUED'
            """.trimIndent(),
        )
        .param("attempts", attempts)
        .param("next_attempt_at", JdbcTime.toDb(nextAttemptAt))
        .param("updated_at", JdbcTime.toDb(Instant.now()))
        .param("id", id)
        .update() > 0

    /** Предел попыток исчерпан. */
    fun markExhausted(id: UUID, attempts: Int, at: Instant): Boolean = jdbc
        .sql(
            """
            UPDATE deliveries
               SET status = 'EXHAUSTED', attempts = :attempts, updated_at = :updated_at
             WHERE id = :id AND status = 'QUEUED'
            """.trimIndent(),
        )
        .param("attempts", attempts)
        .param("updated_at", JdbcTime.toDb(at))
        .param("id", id)
        .update() > 0

    private fun mapRow(rs: ResultSet): DeliveryRow = DeliveryRow(
        id = rs.getObject("id", UUID::class.java),
        eventId = rs.getObject("event_id", UUID::class.java),
        operationId = rs.getObject("operation_id", UUID::class.java),
        reference = rs.getString("reference"),
        eventType = rs.getString("event_type"),
        payload = rs.getString("payload"),
        attempts = rs.getInt("attempts"),
        status = DeliveryStatus.valueOf(rs.getString("status")),
        nextAttemptAt = JdbcTime.fromDbRequired(rs, "next_attempt_at"),
        createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
        updatedAt = JdbcTime.fromDbRequired(rs, "updated_at"),
    )

    private companion object {
        const val COLUMNS =
            "id, event_id, operation_id, reference, event_type, payload, attempts, status, " +
                "next_attempt_at, created_at, updated_at"
    }
}
