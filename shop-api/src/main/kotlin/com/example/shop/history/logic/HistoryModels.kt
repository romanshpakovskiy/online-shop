package com.example.shop.history.logic

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/** Тип операции истории — значения контракта `web/src/api/types.ts` (`HistoryType`). */
enum class HistoryType {
    TOPUP,
    ORDER_PAYMENT,
}

/** Статус операции истории: статусы пополнения и попытки оплаты заказа. */
enum class HistoryStatus {
    PROCESSING,
    CREDITED,
    FAILED,
    SUCCEEDED,
    DECLINED,
}

/** Параметры страницы истории, уже проверенные на границе API. */
data class HistoryQuery(
    val type: HistoryType? = null,
    val from: Instant? = null,
    val to: Instant? = null,
    val limit: Int = DEFAULT_HISTORY_LIMIT,
    val cursor: HistoryCursor? = null,
)

/** Ключ курсора страницы: время операции, тип и идентификатор записи (новые сверху). */
data class HistoryCursor(
    val occurredAt: Instant,
    val type: HistoryType,
    val refId: Long,
) {
    /** Непрозрачный курсор для `next_cursor` и параметра `cursor`. */
    fun encode(): String {
        val raw = "$occurredAt|${type.name}|$refId"
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
    }
}

/** Разбор курсора; нечитаемое значение — null (API отвечает 400 `INVALID_REQUEST`). */
@Suppress("ReturnCount", "SwallowedException") // непрозрачный курсор: любой сбой разбора — null
fun decodeHistoryCursor(raw: String): HistoryCursor? {
    val decoded = try {
        Base64.getUrlDecoder().decode(raw).toString(StandardCharsets.UTF_8)
    } catch (exception: IllegalArgumentException) {
        return null
    }
    val parts = decoded.split('|')
    if (parts.size != CURSOR_PARTS) {
        return null
    }
    val occurredAt = try {
        Instant.parse(parts[0])
    } catch (exception: DateTimeParseException) {
        return null
    }
    val type = HistoryType.entries.firstOrNull { it.name == parts[1] } ?: return null
    val refId = parts[2].toLongOrNull() ?: return null
    return HistoryCursor(occurredAt = occurredAt, type = type, refId = refId)
}

/** Размер страницы по умолчанию. */
const val DEFAULT_HISTORY_LIMIT = 50

/** Предел размера страницы: защищает от запроса всей истории разом. */
const val MAX_HISTORY_LIMIT = 100

private const val CURSOR_PARTS = 3

/** Операция истории — модель логики. */
data class HistoryItemView(
    val id: String,
    val type: HistoryType,
    val title: String,
    val method: String?,
    val status: HistoryStatus,
    val amountMinor: Long,
    val balanceAfterMinor: Long?,
    val restored: Boolean,
    val restoredAt: Instant?,
    val reconciliationRunId: Long?,
    val topupId: Long?,
    val orderId: Long?,
    val occurredAt: Instant,
)

/** Восстановлено сверкой за 30 дней: количество и сумма. */
data class RestoredSummary(
    val count: Long,
    val amountMinor: Long,
)

/** Страница истории: три цифры сверху, операции и курсор следующей страницы. */
data class HistoryPageView(
    val availableMinor: Long,
    val pendingMinor: Long,
    val restored30d: RestoredSummary,
    val items: List<HistoryItemView>,
    val nextCursor: String?,
)
