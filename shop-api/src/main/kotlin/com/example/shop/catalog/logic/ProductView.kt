package com.example.shop.catalog.logic

/** Товар каталога — модель логики (не модель хранения и не модель API). */
data class ProductView(
    val id: Long,
    val slug: String,
    val title: String,
    val description: String,
    val category: String,
    val priceMinor: Long,
)
