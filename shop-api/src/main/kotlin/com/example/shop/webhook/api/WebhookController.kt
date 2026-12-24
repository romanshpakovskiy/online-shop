package com.example.shop.webhook.api

import com.example.shop.shared.Outcome
import com.example.shop.shared.WebhookPayloadTooLarge
import com.example.shop.shared.WebhookSignatureInvalid
import com.example.shop.shared.toResponseEntity
import com.example.shop.webhook.infrastructure.WebhookInboxRepository
import com.example.shop.webhook.logic.IncomingWebhook
import com.example.shop.webhook.logic.WebhookPayloadParser
import com.example.shop.webhook.logic.WebhookVerifier
import jakarta.servlet.http.HttpServletRequest
import java.nio.charset.StandardCharsets
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

/** Заголовок подписи вебхука (docs/architecture.md, §7). */
internal const val SIGNATURE_HEADER = "X-Operator-Signature"

/**
 * Приём вебхуков оператора (ADR-0001): проверить подпись по сырому телу,
 * вставить событие в inbox `ON CONFLICT DO NOTHING` и сразу ответить 200.
 * Зачисление выполняет воркер — в запросе нет бизнес-логики и внешних вызовов.
 */
@RestController
internal class WebhookController(
    private val verifier: WebhookVerifier,
    private val parser: WebhookPayloadParser,
    private val inbox: WebhookInboxRepository,
) {

    private val log = LoggerFactory.getLogger(WebhookController::class.java)

    @Suppress("ReturnCount") // последовательные проверки запроса читаются лучше вложенных when
    @PostMapping("/api/operator/webhooks")
    fun receive(
        @RequestHeader(name = SIGNATURE_HEADER, required = false) signature: String?,
        request: HttpServletRequest,
    ): ResponseEntity<*> {
        if (request.contentLengthLong > MAX_BODY_BYTES) {
            return WebhookPayloadTooLarge.toResponseEntity()
        }
        // Читаем не больше лимита + 1 байт: неаутентифицированный клиент не может
        // заставить сервер буферизовать произвольное тело до проверки подписи.
        val body = request.inputStream.readNBytes(MAX_BODY_BYTES + 1)
        if (body.size > MAX_BODY_BYTES) {
            return WebhookPayloadTooLarge.toResponseEntity()
        }
        if (!verifier.isValid(signature, body)) {
            log.atWarn().log("Вебхук отклонён: неверная подпись")
            return WebhookSignatureInvalid.toResponseEntity()
        }
        return when (val parsed = parser.parse(body)) {
            is Outcome.Err -> parsed.error.toResponseEntity()
            is Outcome.Ok -> accept(parsed.value, body)
        }
    }

    private fun accept(event: IncomingWebhook, body: ByteArray): ResponseEntity<*> {
        val inserted = inbox.insertIfAbsent(
            operatorEventId = event.eventId,
            eventType = event.eventType,
            operationId = event.operationId,
            reference = event.reference,
            body = body.toString(StandardCharsets.UTF_8),
        )
        log.atInfo()
            .addKeyValue("event_id", event.eventId)
            .addKeyValue("topup_id", event.reference)
            .addKeyValue("event_type", event.eventType)
            .addKeyValue("duplicate", !inserted)
            .log("Вебхук принят в inbox")
        return ResponseEntity.ok().build<Any>()
    }

    private companion object {
        /** Предел тела вебхука: контракт события — семь коротких полей. */
        const val MAX_BODY_BYTES = 64 * 1024
    }
}
