package com.example.operatormock.payments

import com.example.operatormock.payments.infrastructure.PaymentRow
import org.springframework.stereotype.Component

/**
 * Точка расширения для T-06 (режимы сбоев): исход завершения платежа выбирается
 * в одной функции. Замена или декорирование этой реализации — способ добавить
 * управляемые отказы без правки сканера.
 */
fun interface CompletionPolicy {

    /** Возвращает конечный статус, в который сканер доведёт платёж. */
    fun resolveOutcome(payment: PaymentRow): PaymentStatus
}

/** Штатное поведение: подтверждённый покупателем платёж всегда доходит до SUCCESS. */
@Component
class AlwaysSucceedPolicy : CompletionPolicy {

    override fun resolveOutcome(payment: PaymentRow): PaymentStatus = PaymentStatus.SUCCESS
}
