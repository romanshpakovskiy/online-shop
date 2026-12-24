package com.example.shop.catalog.logic

import com.example.shop.catalog.infrastructure.ProductRepository
import com.example.shop.catalog.infrastructure.ProductRow
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Каталог товаров витрины: список реальных позиций из базы для экрана «Каталог». */
@Service
internal class CatalogService(private val repository: ProductRepository) {

    /** Все товары каталога; покупательский заголовок не требуется — витрина общая. */
    @Transactional(readOnly = true)
    fun products(): List<ProductView> = repository.findAll().map(::toView)

    /** Товар по идентификатору; null — товара нет. */
    @Transactional(readOnly = true)
    fun product(id: Long): ProductView? = repository.findById(id)?.let(::toView)

    private fun toView(row: ProductRow): ProductView = ProductView(
        id = row.id,
        slug = row.slug,
        title = row.title,
        description = row.description,
        category = row.category,
        priceMinor = row.priceMinor,
    )
}
