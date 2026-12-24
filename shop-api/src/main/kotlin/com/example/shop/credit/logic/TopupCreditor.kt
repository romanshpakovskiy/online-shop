package com.example.shop.credit.logic

import com.example.shop.credit.infrastructure.CreditRepository
import com.example.shop.topups.logic.TopupSource
import java.time.Instant
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Исход зачисления пополнения. */
sealed interface CreditResult {
    /** Платёж зачислен: баланс и леджер изменены в этой же транзакции. */
    data class Credited(
        val customerId: String,
        val amountMinor: Long,
        val balanceAfterMinor: Long,
    ) : CreditResult

    /** Уже зачислено ранее — проводки нет, баланс и источник не меняются (AC-07). */
    data object AlreadyCredited : CreditResult

    /** Пополнения нет — вызывающий код решает, UNKNOWN это или ошибка. */
    data object NotFound : CreditResult
}

/**
 * Единственная точка зачисления пополнения (docs/architecture.md, §6).
 * Одна транзакция: условный переход в CREDITED, изменение счёта и проводка леджера.
 * Пути — воркер вебхуков (`WEBHOOK`), сверка и ручная проверка (`RECONCILIATION`).
 */
@Service
internal class TopupCreditor(private val repository: CreditRepository) {

    /**
     * Зачисляет пополнение с указанным источником. Идемпотентно: повторный вызов
     * после CREDITED возвращает [CreditResult.AlreadyCredited] и ничего не меняет.
     */
    @Transactional
    fun credit(
        topupId: Long,
        source: TopupSource,
        reconciliationRunId: Long? = null,
    ): CreditResult {
        val now = Instant.now()
        val target = repository.creditIfNotCredited(topupId, source, reconciliationRunId, now)
            ?: return noTarget(topupId)
        val balanceAfter = repository.addToBalance(target.customerId, target.amountMinor)
            ?: error("Счёт покупателя ${target.customerId} не найден при зачислении пополнения $topupId")
        repository.insertLedgerEntry(
            customerId = target.customerId,
            topupId = topupId,
            amountMinor = target.amountMinor,
            balanceAfterMinor = balanceAfter,
            at = now,
        )
        return CreditResult.Credited(
            customerId = target.customerId,
            amountMinor = target.amountMinor,
            balanceAfterMinor = balanceAfter,
        )
    }

    private fun noTarget(topupId: Long): CreditResult =
        if (repository.findStatus(topupId) == null) {
            CreditResult.NotFound
        } else {
            CreditResult.AlreadyCredited
        }
}
