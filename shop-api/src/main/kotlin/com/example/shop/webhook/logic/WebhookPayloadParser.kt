package com.example.shop.webhook.logic

import com.example.shop.shared.InvalidRequest
import com.example.shop.shared.MalformedRequestBody
import com.example.shop.shared.Outcome
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Разобранное событие вебхука: поля, нужные inbox и очереди воркера. */
data class IncomingWebhook(
    val eventId: String,
    val eventType: String,
    val operationId: String,
    val reference: String,
)

/** Константы типов событий контракта вебхука (docs/architecture.md, §7). */
internal object WebhookEventTypes {
    const val PAYMENT_CONFIRMED = "payment.confirmed"
    const val PAYMENT_FAILED = "payment.failed"

    val SUPPORTED = setOf(PAYMENT_CONFIRMED, PAYMENT_FAILED)
}

/** Разбор тела вебхука после проверки подписи; ошибка формы — ожидаемый 400. */
@Component
internal class WebhookPayloadParser {

    private val json = JsonMapper.builder().build()

    fun parse(body: ByteArray): Outcome<IncomingWebhook> {
        val node = readNode(body) ?: return Outcome.Err(MalformedRequestBody)
        return parseFields(node)
    }

    /** Нечитаемое тело — ожидаемая ошибка 400; причина не логируется здесь, чтобы не дублировать. */
    @Suppress("SwallowedException")
    private fun readNode(body: ByteArray): JsonNode? = try {
        json.readTree(body).takeIf { it.isObject }
    } catch (exception: JacksonException) {
        null
    }

    private fun parseFields(node: JsonNode): Outcome<IncomingWebhook> {
        val eventId = node.stringField("event_id")
        val eventType = node.stringField("type")?.takeIf { it in WebhookEventTypes.SUPPORTED }
        val operationId = node.stringField("operation_id")
        val reference = node.stringField("reference")
        return when {
            eventId == null -> Outcome.Err(InvalidRequest(field = "event_id"))
            eventType == null -> Outcome.Err(InvalidRequest(field = "type"))
            operationId == null -> Outcome.Err(InvalidRequest(field = "operation_id"))
            reference == null -> Outcome.Err(InvalidRequest(field = "reference"))
            else -> Outcome.Ok(
                IncomingWebhook(
                    eventId = eventId,
                    eventType = eventType,
                    operationId = operationId,
                    reference = reference,
                ),
            )
        }
    }

    private fun JsonNode.stringField(name: String): String? =
        get(name)?.takeIf { it.isString }?.asString()?.trim()?.takeIf { it.isNotEmpty() }
}
