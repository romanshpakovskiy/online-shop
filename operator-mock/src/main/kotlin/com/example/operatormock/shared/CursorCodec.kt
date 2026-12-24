package com.example.operatormock.shared

import org.springframework.http.HttpStatus
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/** Позиция страницы: пара (updated_at, seq), по которой упорядочены операции. */
data class CursorPosition(val updatedAt: Instant, val seq: Long)

/**
 * Непрозрачный курсор страницы списка операций: пара (updated_at, seq),
 * закодированная в Base64URL. Instant кодируется строкой ISO-8601,
 * поэтому точность до микросекунд не теряется.
 */
object CursorCodec {

    private const val SEPARATOR = "|"

    fun encode(position: CursorPosition): String {
        val raw = "${position.updatedAt}$SEPARATOR${position.seq}"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    fun decode(cursor: String): CursorPosition {
        val parts = decodeParts(cursor)
        val updatedAt = parseInstant(parts.getOrNull(0), cursor)
        val seq = parseSeq(parts.getOrNull(1), cursor)
        return CursorPosition(updatedAt, seq)
    }

    private fun decodeParts(cursor: String): List<String> = try {
        String(Base64.getUrlDecoder().decode(cursor), Charsets.UTF_8).split(SEPARATOR)
    } catch (exception: IllegalArgumentException) {
        throw invalidCursor(cursor, exception)
    }

    private fun parseInstant(raw: String?, cursor: String): Instant {
        val value = raw ?: throw invalidCursor(cursor)
        return try {
            Instant.parse(value)
        } catch (exception: DateTimeParseException) {
            throw invalidCursor(cursor, exception)
        }
    }

    private fun parseSeq(raw: String?, cursor: String): Long = raw?.toLongOrNull()
        ?: throw invalidCursor(cursor)

    private fun invalidCursor(cursor: String, cause: Throwable? = null): ApiException = ApiException(
        status = HttpStatus.BAD_REQUEST,
        code = "INVALID_CURSOR",
        message = "Курсор не читается",
        details = mapOf("cursor" to cursor),
        cause = cause,
    )
}
