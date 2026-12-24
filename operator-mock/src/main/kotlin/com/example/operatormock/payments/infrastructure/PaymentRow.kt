package com.example.operatormock.payments.infrastructure

import com.example.operatormock.payments.PaymentStatus
import java.time.Instant
import java.util.UUID

/** Строка таблицы payments — модель хранения, не API. */
data class PaymentRow(
    val id: UUID,
    val merchantReference: String,
    val seq: Long,
    val amountMinor: Long,
    val method: String,
    val status: PaymentStatus,
    val confirmDueAt: Instant?,
    val createdAt: Instant,
    val authorizedAt: Instant?,
    val completedAt: Instant?,
    val updatedAt: Instant,
)
