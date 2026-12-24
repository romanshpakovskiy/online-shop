package com.example.shop.history.logic

import com.example.shop.history.infrastructure.HistoryRepository
import com.example.shop.history.infrastructure.HistoryRow
import com.example.shop.shared.CustomerNotFound
import com.example.shop.shared.Outcome
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * История операций покупателя (AC-08, AC-12): три цифры сверху, операции пополнения
 * и оплаты заказов с остатком после операции и пометкой восстановленных сверкой.
 */
@Service
internal class HistoryService(private val repository: HistoryRepository) {

    /** Страница истории с фильтрами и курсором; чужой покупатель — `CUSTOMER_NOT_FOUND`. */
    @Transactional(readOnly = true)
    fun page(customerId: String, query: HistoryQuery): Outcome<HistoryPageView> {
        if (!repository.customerExists(customerId)) {
            return Outcome.Err(CustomerNotFound(customerId))
        }
        val summary = repository.findSummary(customerId)
        val fetched = repository.listPage(
            customerId = customerId,
            type = query.type,
            from = query.from,
            to = query.to,
            cursor = query.cursor,
            limit = query.limit + 1,
        )
        val pageRows = if (fetched.size > query.limit) fetched.subList(0, query.limit) else fetched
        val nextCursor = if (fetched.size > query.limit) {
            val last = pageRows.last()
            HistoryCursor(occurredAt = last.occurredAt, type = last.type, refId = last.refId).encode()
        } else {
            null
        }
        return Outcome.Ok(
            HistoryPageView(
                availableMinor = summary.availableMinor,
                pendingMinor = summary.pendingMinor,
                restored30d = RestoredSummary(
                    count = summary.restoredCount,
                    amountMinor = summary.restoredAmountMinor,
                ),
                items = pageRows.map { it.toView() },
                nextCursor = nextCursor,
            ),
        )
    }
}

/** Явное преобразование строки истории в модель логики. */
private fun HistoryRow.toView(): HistoryItemView {
    val isRestored = type == HistoryType.TOPUP && source == RESTORED_SOURCE && creditedAt != null
    return HistoryItemView(
        id = if (type == HistoryType.TOPUP) "t-$refId" else "p-$refId",
        type = type,
        title = if (type == HistoryType.TOPUP) "Пополнение №$refId" else "Заказ №${orderId ?: refId}",
        method = method,
        status = status,
        amountMinor = amountMinor,
        balanceAfterMinor = balanceAfterMinor,
        restored = isRestored,
        restoredAt = if (isRestored) creditedAt else null,
        reconciliationRunId = if (isRestored) reconciliationRunId else null,
        topupId = topupId,
        orderId = orderId,
        occurredAt = occurredAt,
    )
}

private const val RESTORED_SOURCE = "RECONCILIATION"
