package com.example.operatormock.admin

import com.example.operatormock.dispatch.FaultSettings
import com.example.operatormock.dispatch.FaultState
import com.example.operatormock.dispatch.FaultsPatch
import com.example.operatormock.dispatch.PatchField
import com.example.operatormock.shared.ApiException
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode

/**
 * Чтение и частичное изменение режимов сбоев (architecture.md, §9; ADR-0005).
 * PUT /admin/faults: отсутствующие поля не меняются, null сбрасывает поле
 * к значению по умолчанию; неизвестные поля и неверные типы — 400 INVALID_REQUEST.
 */
@RestController
class AdminFaultsController(private val faultState: FaultState) {

    @GetMapping("/admin/faults")
    fun get(): FaultsResponse = faultState.snapshot().toResponse()

    @PutMapping("/admin/faults")
    fun update(@RequestBody body: JsonNode): FaultsResponse = faultState.apply(parsePatch(body)).toResponse()

    private fun parsePatch(body: JsonNode): FaultsPatch {
        if (!body.isObject) {
            throw invalid("Тело запроса должно быть JSON-объектом", mapOf("body" to "не объект"))
        }
        var confirmDelayMs: PatchField<Long?> = PatchField.Absent
        var webhookDelayMs: PatchField<Long?> = PatchField.Absent
        var webhookDrop: PatchField<Boolean> = PatchField.Absent
        var webhookDuplicate: PatchField<Boolean> = PatchField.Absent
        var holdDelivery: PatchField<Boolean> = PatchField.Absent
        body.properties().forEach { entry ->
            val name = entry.key
            val value = entry.value
            when (name) {
                CONFIRM_DELAY_MS -> confirmDelayMs = PatchField.Present(parseDelay(name, value))
                WEBHOOK_DELAY_MS -> webhookDelayMs = PatchField.Present(parseDelay(name, value))
                WEBHOOK_DROP -> webhookDrop = PatchField.Present(parseBoolean(name, value))
                WEBHOOK_DUPLICATE -> webhookDuplicate = PatchField.Present(parseBoolean(name, value))
                HOLD_DELIVERY -> holdDelivery = PatchField.Present(parseBoolean(name, value))
                else -> throw invalid(
                    "Неизвестное поле режима сбоев: $name",
                    mapOf("field" to name),
                )
            }
        }
        return FaultsPatch(
            confirmDelayMs = confirmDelayMs,
            webhookDelayMs = webhookDelayMs,
            webhookDrop = webhookDrop,
            webhookDuplicate = webhookDuplicate,
            holdDelivery = holdDelivery,
        )
    }

    private fun parseDelay(field: String, node: JsonNode): Long? {
        if (node.isNull) {
            return null
        }
        if (!node.isIntegralNumber || !node.canConvertToLong()) {
            throw invalid("Поле $field должно быть целым числом миллисекунд", mapOf(field to node.asString()))
        }
        val value = node.asLong()
        if (value < 0 || value > MAX_DELAY_MS) {
            throw invalid(
                "Поле $field должно быть от 0 до $MAX_DELAY_MS мс",
                mapOf(field to value),
            )
        }
        return value
    }

    private fun parseBoolean(field: String, node: JsonNode): Boolean {
        if (node.isNull) {
            return false
        }
        if (!node.isBoolean) {
            throw invalid("Поле $field должно быть true или false", mapOf(field to node.asString()))
        }
        return node.asBoolean()
    }

    private fun invalid(message: String, details: Map<String, Any?>): ApiException = ApiException(
        status = HttpStatus.BAD_REQUEST,
        code = "INVALID_REQUEST",
        message = message,
        details = details,
    )

    private fun FaultSettings.toResponse() = FaultsResponse(
        confirmDelayMs = confirmDelayMs,
        webhookDelayMs = webhookDelayMs,
        webhookDrop = webhookDrop,
        webhookDuplicate = webhookDuplicate,
        holdDelivery = holdDelivery,
    )

    private companion object {
        const val CONFIRM_DELAY_MS = "confirm_delay_ms"
        const val WEBHOOK_DELAY_MS = "webhook_delay_ms"
        const val WEBHOOK_DROP = "webhook_drop"
        const val WEBHOOK_DUPLICATE = "webhook_duplicate"
        const val HOLD_DELIVERY = "hold_delivery"
        const val MAX_DELAY_MS = 86_400_000L
    }
}
