package com.example.shop.history.api

import com.example.shop.account.api.CUSTOMER_ID_HEADER
import com.example.shop.history.logic.DEFAULT_HISTORY_LIMIT
import com.example.shop.history.logic.HistoryQuery
import com.example.shop.history.logic.HistoryService
import com.example.shop.history.logic.HistoryType
import com.example.shop.history.logic.MAX_HISTORY_LIMIT
import com.example.shop.history.logic.decodeHistoryCursor
import com.example.shop.shared.CustomerHeaderRequired
import com.example.shop.shared.InvalidRequest
import com.example.shop.shared.Outcome
import com.example.shop.shared.toResponseEntity
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** API истории операций покупателя (docs/architecture.md, §10). */
@RestController
internal class HistoryController(private val historyService: HistoryService) {

    /**
     * `GET /api/history?type=&from=&to=&limit=&cursor=` — история операций с фильтрами
     * по типу и периоду, курсорной пагинацией и сводкой сверху.
     */
    @Suppress("LongParameterList") // параметры запроса истории перечислены контрактом API
    @GetMapping("/api/history")
    fun history(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @RequestParam(name = "type", required = false) type: String?,
        @RequestParam(name = "from", required = false) from: String?,
        @RequestParam(name = "to", required = false) to: String?,
        @RequestParam(name = "limit", required = false) limit: String?,
        @RequestParam(name = "cursor", required = false) cursor: String?,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val parsed = parseQuery(type, from, to, limit, cursor)) {
            is Outcome.Err -> parsed.error.toResponseEntity()
            is Outcome.Ok -> when (val outcome = historyService.page(customerId, parsed.value)) {
                is Outcome.Ok -> ResponseEntity.ok(outcome.value.toJson())
                is Outcome.Err -> outcome.error.toResponseEntity()
            }
        }
    }

    @Suppress("ReturnCount") // последовательные проверки параметров запроса — ранние выходы
    private fun parseQuery(
        typeRaw: String?,
        fromRaw: String?,
        toRaw: String?,
        limitRaw: String?,
        cursorRaw: String?,
    ): Outcome<HistoryQuery> {
        val type = typeRaw?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            HistoryType.entries.firstOrNull { it.name == raw }
                ?: return Outcome.Err(InvalidRequest(field = "type"))
        }
        val from = when (val parsed = parseOptionalInstant(fromRaw, "from")) {
            is Outcome.Err -> return parsed
            is Outcome.Ok -> parsed.value
        }
        val to = when (val parsed = parseOptionalInstant(toRaw, "to")) {
            is Outcome.Err -> return parsed
            is Outcome.Ok -> parsed.value
        }
        val limit = when (val parsed = parseLimit(limitRaw)) {
            is Outcome.Err -> return parsed
            is Outcome.Ok -> parsed.value
        }
        val cursor = cursorRaw?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            decodeHistoryCursor(raw) ?: return Outcome.Err(InvalidRequest(field = "cursor"))
        }
        return Outcome.Ok(HistoryQuery(type = type, from = from, to = to, limit = limit, cursor = cursor))
    }

    private fun parseOptionalInstant(raw: String?, field: String): Outcome<Instant?> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return Outcome.Ok(null)
        }
        return try {
            Outcome.Ok(OffsetDateTime.parse(trimmed).toInstant())
        } catch (exception: DateTimeParseException) {
            Outcome.Err(InvalidRequest(field = field))
        }
    }

    private fun parseLimit(raw: String?): Outcome<Int> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return Outcome.Ok(DEFAULT_HISTORY_LIMIT)
        }
        val value = trimmed.toIntOrNull()
        return if (value != null && value in 1..MAX_HISTORY_LIMIT) {
            Outcome.Ok(value)
        } else {
            Outcome.Err(InvalidRequest(field = "limit"))
        }
    }
}
