package com.example.shop.history.api

import com.example.shop.history.logic.HistoryItemView
import com.example.shop.history.logic.HistoryPageView
import com.example.shop.history.logic.HistoryStatus
import com.example.shop.history.logic.HistoryType
import com.example.shop.history.logic.RestoredSummary
import com.fasterxml.jackson.annotation.JsonProperty
import java.time.Instant

/** Операция истории — ровно поля типа `HistoryItem` из `web/src/api/types.ts`. */
data class HistoryItemJson(
    val id: String,
    val type: HistoryType,
    val title: String,
    val method: String?,
    val status: HistoryStatus,
    val amountMinor: Long,
    val balanceAfterMinor: Long?,
    val restored: Boolean,
    val restoredAt: Instant?,
    val reconciliationRunId: String?,
    val topupId: String?,
    val orderId: String?,
    val occurredAt: Instant,
)

/** Восстановлено сверкой за 30 дней. */
data class Restored30dJson(
    val count: Long,
    val amountMinor: Long,
)

/** Ответ `GET /api/history`: три цифры сверху, операции и курсор следующей страницы. */
data class HistoryPageJson(
    val availableMinor: Long,
    val pendingMinor: Long,
    @get:JsonProperty("restored_30d")
    val restored30d: Restored30dJson,
    val items: List<HistoryItemJson>,
    val nextCursor: String?,
)

/** Явное преобразование модели логики в модель API. */
internal fun RestoredSummary.toJson(): Restored30dJson =
    Restored30dJson(count = count, amountMinor = amountMinor)

/** Явное преобразование модели логики в модель API. */
internal fun HistoryItemView.toJson(): HistoryItemJson = HistoryItemJson(
    id = id,
    type = type,
    title = title,
    method = method,
    status = status,
    amountMinor = amountMinor,
    balanceAfterMinor = balanceAfterMinor,
    restored = restored,
    restoredAt = restoredAt,
    reconciliationRunId = reconciliationRunId?.toString(),
    topupId = topupId?.toString(),
    orderId = orderId?.toString(),
    occurredAt = occurredAt,
)

/** Явное преобразование модели логики в модель API. */
internal fun HistoryPageView.toJson(): HistoryPageJson = HistoryPageJson(
    availableMinor = availableMinor,
    pendingMinor = pendingMinor,
    restored30d = restored30d.toJson(),
    items = items.map { it.toJson() },
    nextCursor = nextCursor,
)
