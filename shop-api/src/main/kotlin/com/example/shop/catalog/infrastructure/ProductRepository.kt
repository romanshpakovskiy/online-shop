package com.example.shop.catalog.infrastructure

import java.sql.ResultSet
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Строка таблицы `products` — модель хранения. */
data class ProductRow(
    val id: Long,
    val slug: String,
    val title: String,
    val description: String,
    val category: String,
    val priceMinor: Long,
)

/** Доступ к каталогу товаров: только явный параметризованный SQL (AGENTS.md). */
@Repository
internal class ProductRepository(private val jdbc: JdbcClient) {

    /** Все товары каталога в стабильном порядке по идентификатору. */
    fun findAll(): List<ProductRow> = jdbc
        .sql(
            """
            SELECT id, slug, title, description, category, price_minor
              FROM products
             ORDER BY id
            """.trimIndent(),
        )
        .query { rs, _ -> mapRow(rs) }
        .list()

    /** Товар каталога по идентификатору — для оформления заказа из витрины. */
    fun findById(id: Long): ProductRow? = jdbc
        .sql(
            """
            SELECT id, slug, title, description, category, price_minor
              FROM products
             WHERE id = :id
            """.trimIndent(),
        )
        .param("id", id)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    private fun mapRow(rs: ResultSet): ProductRow = ProductRow(
        id = rs.getLong("id"),
        slug = rs.getString("slug"),
        title = rs.getString("title"),
        description = rs.getString("description"),
        category = rs.getString("category"),
        priceMinor = rs.getLong("price_minor"),
    )
}
