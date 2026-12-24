package com.example.operatormock.operations.infrastructure

import com.example.operatormock.shared.CursorPosition
import com.example.operatormock.shared.JdbcTime
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Чтение операций для API: явный параметризованный SQL, порядок (updated_at, seq). */
@Repository
class OperationReadRepository(private val jdbc: JdbcClient) {

    /** Страница операций, изменённых с момента; с курсором — строго после позиции курсора. */
    fun findPage(updatedSince: Instant, limit: Int, cursor: CursorPosition?): List<OperationRow> {
        val sql = if (cursor == null) {
            """
            SELECT ${COLUMNS}
              FROM payments
             WHERE updated_at >= :updated_since
             ORDER BY updated_at, seq
             LIMIT :limit
            """.trimIndent()
        } else {
            """
            SELECT ${COLUMNS}
              FROM payments
             WHERE updated_at >= :updated_since
               AND (updated_at, seq) > (:cursor_updated_at, :cursor_seq)
             ORDER BY updated_at, seq
             LIMIT :limit
            """.trimIndent()
        }
        val statement = jdbc.sql(sql).param("updated_since", JdbcTime.toDb(updatedSince)).param("limit", limit)
        val withCursor = cursor
            ?.let {
                statement
                    .param("cursor_updated_at", JdbcTime.toDb(it.updatedAt))
                    .param("cursor_seq", it.seq)
            }
            ?: statement
        return withCursor.query { rs, _ -> mapRow(rs) }.list()
    }

    fun findById(id: UUID): OperationRow? = jdbc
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

    fun findByReference(reference: String): OperationRow? = jdbc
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

    private fun mapRow(rs: ResultSet): OperationRow = OperationRow(
        id = rs.getObject("id", UUID::class.java),
        merchantReference = rs.getString("merchant_reference"),
        seq = rs.getLong("seq"),
        amountMinor = rs.getLong("amount_minor"),
        method = rs.getString("method"),
        status = rs.getString("status"),
        createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
        authorizedAt = JdbcTime.fromDb(rs, "authorized_at"),
        completedAt = JdbcTime.fromDb(rs, "completed_at"),
        updatedAt = JdbcTime.fromDbRequired(rs, "updated_at"),
    )

    private companion object {
        const val COLUMNS =
            "id, merchant_reference, seq, amount_minor, method, status, " +
                "created_at, authorized_at, completed_at, updated_at"
    }
}
