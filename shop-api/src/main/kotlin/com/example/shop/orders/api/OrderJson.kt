package com.example.shop.orders.api

import com.example.shop.orders.logic.OrderStatus
import com.example.shop.orders.logic.OrderView
import java.time.Instant

/** Позиция состава заказа — поля типа `OrderItem` из `web/src/api/types.ts`. */
data class OrderItemJson(
    val title: String,
    val amountMinor: Long,
)

/** Ответ заказа — ровно поля типа `Order` из `web/src/api/types.ts`. */
data class OrderJson(
    val id: String,
    val customerId: String,
    val status: OrderStatus,
    val items: List<OrderItemJson>,
    val totalMinor: Long,
    val createdAt: Instant,
    val paidAt: Instant?,
)

/** Явное преобразование модели логики в модель API. */
internal fun OrderView.toJson(): OrderJson = OrderJson(
    id = id.toString(),
    customerId = customerId,
    status = status,
    items = items.map { OrderItemJson(title = it.title, amountMinor = it.amountMinor) },
    totalMinor = totalMinor,
    createdAt = createdAt,
    paidAt = paidAt,
)
