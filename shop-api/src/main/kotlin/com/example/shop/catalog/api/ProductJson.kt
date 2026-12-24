package com.example.shop.catalog.api

import com.example.shop.catalog.logic.ProductView

/** Ответ `GET /api/products`: товар каталога — поля типа `Product` из `web/src/api/types.ts`. */
data class ProductJson(
    val id: String,
    val slug: String,
    val title: String,
    val description: String,
    val category: String,
    val priceMinor: Long,
)

/** Явное преобразование модели логики в модель API. */
internal fun ProductView.toJson(): ProductJson = ProductJson(
    id = id.toString(),
    slug = slug,
    title = title,
    description = description,
    category = category,
    priceMinor = priceMinor,
)
