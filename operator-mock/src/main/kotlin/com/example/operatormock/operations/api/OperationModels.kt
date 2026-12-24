package com.example.operatormock.operations.api

import java.time.Instant
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.annotation.JsonNaming

/**
 * Операция оператора в API (architecture.md, §9): operation_id — строка,
 * время — ISO-8601. Поле `reference` — ссылка на пополнение магазина.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class OperationResource(
    val operationId: String,
    val reference: String,
    val amountMinor: Long,
    val method: String,
    val status: String,
    val seq: Long,
    val createdAt: Instant,
    val authorizedAt: Instant?,
    val completedAt: Instant?,
    val updatedAt: Instant,
)

/** Страница списка операций с курсором на следующую страницу. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class OperationsPage(
    val items: List<OperationResource>,
    val nextCursor: String?,
)
