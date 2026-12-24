package com.example.shop.orders.api

import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.annotation.JsonNaming

/** Тело `POST /api/orders`: оформление заказа из товара каталога `{"product_id":"1"}`. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class CreateOrderRequest(
    val productId: String? = null,
)
