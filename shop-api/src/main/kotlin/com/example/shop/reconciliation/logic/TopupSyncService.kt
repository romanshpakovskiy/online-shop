package com.example.shop.reconciliation.logic

import com.example.shop.credit.logic.CreditResult
import com.example.shop.credit.logic.OperationLookupOutcome
import com.example.shop.credit.logic.OperatorOperation
import com.example.shop.credit.logic.OperatorOperationStatus
import com.example.shop.credit.logic.TopupCreditor
import com.example.shop.topups.infrastructure.TopupRepository
import com.example.shop.topups.logic.TopupFailureReason
import com.example.shop.topups.logic.TopupSource
import java.time.Instant
import org.springframework.stereotype.Component

/** Исход применения сведений оператора к одному пополнению. */
sealed interface TopupSyncOutcome {
    /** Зачислено сверкой через [TopupCreditor]; баланс и леджер изменены. */
    data class Credited(
        val topupId: Long,
        val amountMinor: Long,
        val balanceAfterMinor: Long,
    ) : TopupSyncOutcome

    /** Уже зачислено ранее: баланс, статус и источник не меняются (AC-07). */
    data class AlreadyCredited(val topupId: Long) : TopupSyncOutcome

    /** Оператор сообщил FAILED — «Не прошло», причина DECLINED. */
    data class Declined(val topupId: Long) : TopupSyncOutcome

    /** Оператор не знает операцию (404) — «Не прошло», причина NOT_FOUND. */
    data class NotFound(val topupId: Long) : TopupSyncOutcome

    /** Оператор всё ещё PENDING дольше срока — «Не прошло», причина EXPIRED. */
    data class Expired(val topupId: Long) : TopupSyncOutcome

    /** Оператор сообщил AUTHORIZED — запомнено время оплаты, пополнение ждёт. */
    data class PaidAtStored(val topupId: Long, val paidAt: Instant) : TopupSyncOutcome

    /** Ссылка оператора не соответствует пополнению магазина. */
    data class UnknownReference(val reference: String) : TopupSyncOutcome

    /** Состояние не требует изменений (уже завершено, PENDING в списке, гонка статусов). */
    data class NoChange(val topupId: Long?) : TopupSyncOutcome
}

/**
 * Применение сведений оператора к пополнению по правилам docs/architecture.md, §4 и §8.
 * Общий для планового цикла (список операций и зависшие пополнения) и ручной проверки.
 * Зачисление — только через [TopupCreditor]; переходы статусов — условными UPDATE.
 */
@Component
internal class TopupSyncService(
    private val topups: TopupRepository,
    private val creditor: TopupCreditor,
) {

    /**
     * Список операций оператора: SUCCESS — зачислить, FAILED — «Не прошло»,
     * AUTHORIZED — запомнить время оплаты; PENDING в списке только ждёт.
     */
    fun applyListedOperation(operation: OperatorOperation, runId: Long): TopupSyncOutcome {
        val topupId = operation.reference.trim().toLongOrNull()
        if (topupId == null || topups.findById(topupId) == null) {
            return TopupSyncOutcome.UnknownReference(operation.reference)
        }
        return when (operation.status) {
            OperatorOperationStatus.SUCCESS -> credit(topupId, operation.reference, runId)
            OperatorOperationStatus.FAILED -> decline(topupId)
            OperatorOperationStatus.AUTHORIZED ->
                storePaidAt(topupId, operation.authorizedAt ?: operation.updatedAt)
            OperatorOperationStatus.PENDING -> TopupSyncOutcome.NoChange(topupId)
        }
    }

    /**
     * Проверка одного пополнения по ссылке (зависшее или «Проверить сейчас»):
     * SUCCESS — зачислить, FAILED — «Не прошло» DECLINED, PENDING — истекшим считается
     * только зависшее пополнение (allowExpire = true), иначе ждём оплаты покупателем;
     * 404 — «Не прошло» NOT_FOUND, AUTHORIZED — оставить и запомнить время оплаты.
     */
    fun applyLookup(
        topupId: Long,
        lookup: OperationLookupOutcome,
        runId: Long,
        allowExpire: Boolean = true,
    ): TopupSyncOutcome = when (lookup) {
        OperationLookupOutcome.Unavailable -> error("Недоступность оператора обрабатывается до применения")
        OperationLookupOutcome.NotFound -> applyNotFound(topupId)
        is OperationLookupOutcome.Found -> applyFound(topupId, lookup.operation, runId, allowExpire)
    }

    private fun applyFound(
        topupId: Long,
        operation: OperatorOperation,
        runId: Long,
        allowExpire: Boolean,
    ): TopupSyncOutcome {
        if (topups.findById(topupId) == null) {
            return TopupSyncOutcome.UnknownReference(topupId.toString())
        }
        return when (operation.status) {
            OperatorOperationStatus.SUCCESS -> credit(topupId, topupId.toString(), runId)
            OperatorOperationStatus.FAILED -> decline(topupId)
            OperatorOperationStatus.PENDING ->
                if (allowExpire) expire(topupId) else TopupSyncOutcome.NoChange(topupId)
            OperatorOperationStatus.AUTHORIZED -> storePaidAt(topupId, operation.authorizedAt ?: operation.updatedAt)
        }
    }

    private fun applyNotFound(topupId: Long): TopupSyncOutcome =
        if (topups.findById(topupId) == null) {
            TopupSyncOutcome.UnknownReference(topupId.toString())
        } else if (topups.markFailedIfProcessing(topupId, TopupFailureReason.NOT_FOUND, Instant.now())) {
            TopupSyncOutcome.NotFound(topupId)
        } else {
            TopupSyncOutcome.NoChange(topupId)
        }

    private fun credit(topupId: Long, reference: String, runId: Long): TopupSyncOutcome =
        when (val result = creditor.credit(topupId, TopupSource.RECONCILIATION, runId)) {
            is CreditResult.Credited -> TopupSyncOutcome.Credited(
                topupId = topupId,
                amountMinor = result.amountMinor,
                balanceAfterMinor = result.balanceAfterMinor,
            )
            CreditResult.AlreadyCredited -> TopupSyncOutcome.AlreadyCredited(topupId)
            CreditResult.NotFound -> TopupSyncOutcome.UnknownReference(reference)
        }

    private fun decline(topupId: Long): TopupSyncOutcome =
        if (topups.markFailedIfProcessing(topupId, TopupFailureReason.DECLINED, Instant.now())) {
            TopupSyncOutcome.Declined(topupId)
        } else {
            TopupSyncOutcome.NoChange(topupId)
        }

    private fun expire(topupId: Long): TopupSyncOutcome =
        if (topups.markFailedIfProcessing(topupId, TopupFailureReason.EXPIRED, Instant.now())) {
            TopupSyncOutcome.Expired(topupId)
        } else {
            TopupSyncOutcome.NoChange(topupId)
        }

    private fun storePaidAt(topupId: Long, paidAt: Instant): TopupSyncOutcome =
        if (topups.updatePaidAtIfProcessing(topupId, paidAt)) {
            TopupSyncOutcome.PaidAtStored(topupId, paidAt)
        } else {
            TopupSyncOutcome.NoChange(topupId)
        }
}

/** Учитывает исход применения в счётчиках цикла/ручной проверки. */
internal fun ReconciliationCounters.record(outcome: TopupSyncOutcome) {
    when (outcome) {
        is TopupSyncOutcome.Credited -> credited++
        is TopupSyncOutcome.Declined -> failed++
        is TopupSyncOutcome.NotFound -> failed++
        is TopupSyncOutcome.Expired -> expired++
        is TopupSyncOutcome.UnknownReference -> unknown++
        is TopupSyncOutcome.AlreadyCredited,
        is TopupSyncOutcome.PaidAtStored,
        is TopupSyncOutcome.NoChange,
        -> Unit
    }
}
