package com.example.operatormock.operations.infrastructure

import java.time.Instant
import java.util.UUID

/** Строка чтения операции из таблицы payments — модель хранения, не API. */
data class OperationRow(
    val id: UUID,
    val merchantReference: String,
    val seq: Long,
    val amountMinor: Long,
    val method: String,
    val status: String,
    val createdAt: Instant,
    val authorizedAt: Instant?,
    val completedAt: Instant?,
    val updatedAt: Instant,
)
