package com.example.shop.payments.logic

import com.example.shop.orders.logic.OrderView

/** Статус попытки оплаты заказа (docs/architecture.md, §5): успешная или отклонённая. */
enum class PaymentStatus {
    SUCCEEDED,
    DECLINED,
}

/** Результат оплаты: заказ и признак новой оплаты (201 против 200 при повторе ключа). */
data class PaidOrderResult(
    val order: OrderView,
    val created: Boolean,
)
