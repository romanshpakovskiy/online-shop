package com.example.shop.catalog.api

import com.example.shop.support.IntegrationTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import tools.jackson.databind.json.JsonMapper

/** GET /api/products: витрина отдаёт реальные товары из таблицы products. */
internal class CatalogApiTest : IntegrationTestBase() {

    @Test
    fun `каталог отдаёт товары из базы без покупательского заголовка`() {
        insertProduct(
            id = 2,
            slug = "mechanical-keyboard",
            title = "Механическая клавиатура",
            description = "Компактная клавиатура 75% с hot-swap переключателями.",
            category = "Периферия",
            priceMinor = 8000,
        )
        insertProduct(
            id = 1,
            slug = "wireless-headphones",
            title = "Беспроводные наушники",
            description = "Наложные наушники с шумоподавлением.",
            category = "Аудио",
            priceMinor = 4800,
        )

        val response = mockMvc.get("/api/products").andReturn()
        assertThat(response.response.status).isEqualTo(200)

        val items = JSON.readTree(response.response.contentAsString)
        assertThat(items.size()).isEqualTo(2)
        assertThat(items.values().map { it.get("id").asString() }).containsExactly("1", "2")
        val first = items.get(0)
        assertThat(first.properties().asSequence().map { it.key }.toSet()).containsExactlyInAnyOrder(
            "id", "slug", "title", "description", "category", "price_minor",
        )
        assertThat(first.get("slug").asString()).isEqualTo("wireless-headphones")
        assertThat(first.get("title").asString()).isEqualTo("Беспроводные наушники")
        assertThat(first.get("description").asString()).isEqualTo("Наложные наушники с шумоподавлением.")
        assertThat(first.get("category").asString()).isEqualTo("Аудио")
        assertThat(first.get("price_minor").asLong()).isEqualTo(4800)
        assertBalanceInvariant()
    }

    @Test
    fun `пустой каталог возвращает пустой список`() {
        val response = mockMvc.get("/api/products").andReturn()
        assertThat(response.response.status).isEqualTo(200)
        assertThat(JSON.readTree(response.response.contentAsString).size()).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Suppress("LongParameterList") // явные поля строки products для теста
    private fun insertProduct(
        id: Long,
        slug: String,
        title: String,
        description: String,
        category: String,
        priceMinor: Long,
    ) {
        jdbc.sql(
            """
            INSERT INTO products (id, slug, title, description, category, price_minor)
            VALUES (:id, :slug, :title, :description, :category, :price_minor)
            """.trimIndent(),
        )
            .param("id", id)
            .param("slug", slug)
            .param("title", title)
            .param("description", description)
            .param("category", category)
            .param("price_minor", priceMinor)
            .update()
    }

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
