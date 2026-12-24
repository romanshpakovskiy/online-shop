package com.example.shop.orders.logic

import java.time.Instant

/** Статус заказа (docs/architecture.md, §4): новый или оплаченный. */
enum class OrderStatus {
    NEW,
    PAID,
}

/** Позиция состава заказа; в базе — элемент JSONB `items`. */
data class OrderItem(val title: String, val amountMinor: Long)

/** Заказ — модель логики: не модель хранения и не модель API. */
data class OrderView(
    val id: Long,
    val customerId: String,
    val status: OrderStatus,
    val items: List<OrderItem>,
    val totalMinor: Long,
    val createdAt: Instant,
    val paidAt: Instant?,
)
