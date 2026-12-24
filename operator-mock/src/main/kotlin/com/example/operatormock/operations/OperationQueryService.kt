package com.example.operatormock.operations

import com.example.operatormock.operations.api.OperationResource
import com.example.operatormock.operations.api.OperationsPage
import com.example.operatormock.operations.infrastructure.OperationReadRepository
import com.example.operatormock.operations.infrastructure.OperationRow
import com.example.operatormock.shared.ApiException
import com.example.operatormock.shared.CursorCodec
import com.example.operatormock.shared.CursorPosition
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service

/**
 * Список операций с курсором (architecture.md, §8 и §9) и поиск одной операции
 * по идентификатору и по ссылке магазина — второй канал сведений наряду с вебхуками (AC-05).
 */
@Service
class OperationQueryService(private val repository: OperationReadRepository) {

    /** Страница операций, изменённых с момента updated_since, по возрастанию (updated_at, seq). */
    fun list(rawUpdatedSince: String?, rawLimit: Int?, rawCursor: String?): OperationsPage {
        val updatedSince = rawUpdatedSince?.let { parseUpdatedSince(it) } ?: Instant.EPOCH
        val limit = (rawLimit ?: DEFAULT_LIMIT).coerceIn(MIN_LIMIT, MAX_LIMIT)
        val cursor = rawCursor?.let { CursorCodec.decode(it) }
        val rows = repository.findPage(updatedSince, limit + 1, cursor)
        val hasNext = rows.size > limit
        val pageRows = rows.take(limit)
        val nextCursor = if (hasNext && pageRows.isNotEmpty()) {
            val last = pageRows.last()
            CursorCodec.encode(CursorPosition(last.updatedAt, last.seq))
        } else {
            null
        }
        return OperationsPage(items = pageRows.map(::toResource), nextCursor = nextCursor)
    }

    /** Одна операция по идентификатору; неизвестная — 404 OPERATION_NOT_FOUND. */
    fun byId(rawOperationId: String): OperationResource {
        val operationId = parseOperationId(rawOperationId)
        return repository.findById(operationId)?.let(::toResource) ?: notFound(mapOf("operation_id" to rawOperationId))
    }

    /** Одна операция по ссылке магазина; неизвестная — 404 OPERATION_NOT_FOUND. */
    fun byReference(reference: String): OperationResource =
        repository.findByReference(reference)?.let(::toResource) ?: notFound(mapOf("reference" to reference))

    private fun toResource(row: OperationRow) = OperationResource(
        operationId = row.id.toString(),
        reference = row.merchantReference,
        amountMinor = row.amountMinor,
        method = row.method,
        status = row.status,
        seq = row.seq,
        createdAt = row.createdAt,
        authorizedAt = row.authorizedAt,
        completedAt = row.completedAt,
        updatedAt = row.updatedAt,
    )

    private fun parseUpdatedSince(raw: String): Instant = try {
        Instant.parse(raw)
    } catch (exception: DateTimeParseException) {
        throw ApiException(
            status = HttpStatus.BAD_REQUEST,
            code = "INVALID_REQUEST",
            message = "updated_since должен быть моментом ISO-8601",
            details = mapOf("updated_since" to raw),
        )
    }

    private fun parseOperationId(raw: String): UUID = try {
        UUID.fromString(raw)
    } catch (exception: IllegalArgumentException) {
        // Не-UUID идентификатор операций не существует — это тот же 404, а не 500.
        throw notFound(mapOf("operation_id" to raw), exception)
    }

    private fun notFound(details: Map<String, String>, cause: Throwable? = null): Nothing = throw ApiException(
        status = HttpStatus.NOT_FOUND,
        code = "OPERATION_NOT_FOUND",
        message = "Операция не найдена",
        details = details,
        cause = cause,
    )

    private companion object {
        const val DEFAULT_LIMIT = 100
        const val MIN_LIMIT = 1
        const val MAX_LIMIT = 500
    }
}
