package com.example.shop.reconciliation.api

import com.example.shop.reconciliation.infrastructure.ReconciliationProperties
import com.example.shop.reconciliation.logic.ReconciliationService
import com.example.shop.shared.InvalidRequest
import com.example.shop.shared.toResponseEntity
import java.time.Instant
import java.time.format.DateTimeParseException
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Журнал сверки и список восстановленных операций (docs/architecture.md, §8 и §10):
 * `GET /api/reconciliation/runs?limit=` и `GET /api/reconciliation/restored?from=&to=`.
 * Форма ответов — типы `ReconciliationRun` и `RestoredItem` из `web/src/api/types.ts`.
 */
@RestController
internal class ReconciliationController(
    private val service: ReconciliationService,
    private val properties: ReconciliationProperties,
) {

    @GetMapping("/api/reconciliation/runs")
    fun runs(@RequestParam(name = "limit", required = false) rawLimit: String?): ResponseEntity<*> {
        val limit = parseLimit(rawLimit) ?: return InvalidRequest(field = "limit").toResponseEntity()
        val runs = service.listRuns(limit).map { it.toJson() }
        return ResponseEntity.ok(runs)
    }

    @Suppress("ReturnCount") // отдельные проверки границ периода — цепочка ранних выходов
    @GetMapping("/api/reconciliation/restored")
    fun restored(
        @RequestParam(name = "from", required = false) rawFrom: String?,
        @RequestParam(name = "to", required = false) rawTo: String?,
    ): ResponseEntity<*> {
        val fromText = rawFrom?.trim().orEmpty()
        val toText = rawTo?.trim().orEmpty()
        val from = parseInstant(fromText)
        if (fromText.isNotEmpty() && from == null) {
            return InvalidRequest(field = "from").toResponseEntity()
        }
        val to = parseInstant(toText)
        if (toText.isNotEmpty() && to == null) {
            return InvalidRequest(field = "to").toResponseEntity()
        }
        val restored = service.listRestored(from, to).map { it.toJson() }
        return ResponseEntity.ok(restored)
    }

    private fun parseLimit(raw: String?): Int? {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isEmpty()) {
            properties.runsDefaultLimit
        } else {
            trimmed.toIntOrNull()?.takeIf { it in 1..properties.runsMaxLimit }
        }
    }

    private fun parseInstant(trimmed: String): Instant? {
        if (trimmed.isEmpty()) {
            return null
        }
        return try {
            Instant.parse(trimmed)
        } catch (exception: DateTimeParseException) {
            null
        }
    }
}
