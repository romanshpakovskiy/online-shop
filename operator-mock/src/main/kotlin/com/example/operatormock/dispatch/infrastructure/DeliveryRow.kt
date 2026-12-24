package com.example.operatormock.dispatch.infrastructure

import java.time.Instant
import java.util.UUID

/** Состояние доставки вебхука. */
enum class DeliveryStatus {
    QUEUED,
    DELIVERED,
    EXHAUSTED,
}

/** Строка таблицы deliveries — модель хранения, не API. */
data class DeliveryRow(
    val id: UUID,
    val eventId: UUID,
    val operationId: UUID,
    val reference: String,
    val eventType: String,
    val payload: String,
    val attempts: Int,
    val status: DeliveryStatus,
    val nextAttemptAt: Instant,
    val createdAt: Instant,
    val updatedAt: Instant,
)
