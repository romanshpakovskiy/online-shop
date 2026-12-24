package com.example.operatormock.admin

import java.time.Instant
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.annotation.JsonNaming

/** Режимы сбоев в API: null у задержки — штатная настройка. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class FaultsResponse(
    val confirmDelayMs: Long?,
    val webhookDelayMs: Long?,
    val webhookDrop: Boolean,
    val webhookDuplicate: Boolean,
    val holdDelivery: Boolean,
)

/** Результат повторной доставки события платежа с новым event_id. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class RedeliveryResource(
    val eventId: String,
    val operationId: String,
    val reference: String,
    val eventType: String,
)

/** Результат FLUSH: снято удержание и столько доставок сделано созревшими. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class FlushResource(
    val released: Int,
    val holdDelivery: Boolean,
)

/** Строка очереди доставок для административного просмотра. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class DeliveryResource(
    val id: String,
    val eventId: String,
    val operationId: String,
    val reference: String,
    val eventType: String,
    val payload: String,
    val attempts: Int,
    val status: String,
    val nextAttemptAt: Instant,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** Страница очереди доставок. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class DeliveriesPage(
    val items: List<DeliveryResource>,
    val nextOffset: Int?,
)
