package com.example.shop.reconciliation.api

import com.example.shop.reconciliation.logic.ReconciliationRunStatus
import com.example.shop.reconciliation.logic.ReconciliationRunView
import com.example.shop.reconciliation.logic.ReconciliationTrigger
import com.example.shop.reconciliation.logic.RestoredTopupView
import java.time.Instant

/**
 * Запуск сверки — ровно поля типа `ReconciliationRun` из `web/src/api/types.ts`.
 * Идентификаторы — строки; время — ISO-8601 UTC; в JSON поле `trigger` (в базе `trigger_type`).
 */
data class ReconciliationRunJson(
    val id: String,
    val trigger: ReconciliationTrigger,
    val status: ReconciliationRunStatus,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val scanned: Int,
    val credited: Int,
    val failed: Int,
    val expired: Int,
    val unknown: Int,
    val error: String?,
)

/** Восстановленная сверкой операция — ровно поля типа `RestoredItem` из types.ts. */
data class RestoredItemJson(
    val topupId: String,
    val amountMinor: Long,
    val reconciliationRunId: String,
    val creditedAt: Instant,
)

/** Явное преобразование модели логики в модель API. */
internal fun ReconciliationRunView.toJson(): ReconciliationRunJson = ReconciliationRunJson(
    id = id.toString(),
    trigger = trigger,
    status = status,
    startedAt = startedAt,
    finishedAt = finishedAt,
    scanned = scanned,
    credited = credited,
    failed = failed,
    expired = expired,
    unknown = unknown,
    error = error,
)

/** Явное преобразование модели логики в модель API. */
internal fun RestoredTopupView.toJson(): RestoredItemJson = RestoredItemJson(
    topupId = topupId.toString(),
    amountMinor = amountMinor,
    reconciliationRunId = reconciliationRunId.toString(),
    creditedAt = creditedAt,
)
