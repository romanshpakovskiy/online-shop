package com.example.operatormock.dispatch

import com.fasterxml.jackson.annotation.JsonValue
import java.time.Instant
import java.util.UUID
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.annotation.JsonNaming

/** Тип события вебхука; наружу уходит точечное имя контракта. */
enum class WebhookEventType(@get:JsonValue val wireName: String) {
    PAYMENT_CONFIRMED("payment.confirmed"),
    PAYMENT_FAILED("payment.failed"),
}

/**
 * Событие о завершении платежа — тело вебхука (контракт architecture.md, §7):
 * {"event_id","type","operation_id","reference","amount_minor","method","occurred_at"}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class WebhookEvent(
    val eventId: UUID,
    val type: WebhookEventType,
    val operationId: UUID,
    val reference: String,
    val amountMinor: Long,
    val method: String,
    val occurredAt: Instant,
)
