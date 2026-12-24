package com.example.shop.topups.api

import com.example.shop.topups.logic.TopupFailureReason
import com.example.shop.topups.logic.TopupMethod
import com.example.shop.topups.logic.TopupSource
import com.example.shop.topups.logic.TopupStatus
import com.example.shop.topups.logic.TopupView
import java.time.Instant

/**
 * Тело создания пополнения: `{"amount_minor","method"}` (SPEC §5, AC-01).
 * Поля nullable: отсутствие и неверный тип дают стабильный 400/422, а не 500 привязки.
 */
data class CreateTopupRequest(
    val amountMinor: Long? = null,
    val method: String? = null,
)

/**
 * Ответ пополнения — ровно поля типа `Topup` из `web/src/api/types.ts`.
 * Идентификаторы и номер цикла сверки — строки; время — ISO-8601 UTC.
 */
data class TopupJson(
    val id: String,
    val customerId: String,
    val amountMinor: Long,
    val method: TopupMethod,
    val status: TopupStatus,
    val source: TopupSource?,
    val failureReason: TopupFailureReason?,
    val reconciliationRunId: String?,
    val createdAt: Instant,
    val paidAt: Instant?,
    val creditedAt: Instant?,
    val failedAt: Instant?,
)

/** Явное преобразование модели логики в модель API. */
internal fun TopupView.toJson(): TopupJson = TopupJson(
    id = id.toString(),
    customerId = customerId,
    amountMinor = amountMinor,
    method = method,
    status = status,
    source = source,
    failureReason = failureReason,
    reconciliationRunId = reconciliationRunId?.toString(),
    createdAt = createdAt,
    paidAt = paidAt,
    creditedAt = creditedAt,
    failedAt = failedAt,
)
