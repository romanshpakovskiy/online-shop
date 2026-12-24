package com.example.shop.orders.api

import com.example.shop.support.OrderHistoryTestSupport
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/** GET /api/orders, GET /api/orders/{id} и ошибки оплаты заказа: контракт и границы. */
internal class OrderApiTest : OrderHistoryTestSupport() {

    @Test
    @Suppress("LongMethod") // один сценарий контракта: список, заказ и ошибки чтения
    fun `GET заказов отдаёт только заказы покупателя и поля контракта`() {
        insertCustomer("roman", "Роман", "Р")
        insertCustomer("alice", "Алиса", "А")
        val older = insertOrder(
            customerId = "roman",
            totalMinor = 5000,
            createdAt = Instant.parse("2026-12-20T10:00:00Z"),
        )
        val newer = insertOrder(
            customerId = "roman",
            totalMinor = 8000,
            status = "PAID",
            createdAt = Instant.parse("2026-12-21T10:00:00Z"),
            paidAt = Instant.parse("2026-12-21T10:01:00Z"),
        )
        insertOrder("alice", 3000)

        val list = mockMvc.get("/api/orders") { header("X-Customer-Id", "roman") }.andReturn()
        assertThat(list.response.status).isEqualTo(200)
        val array = JSON.readTree(list.response.contentAsString)
        assertThat(array.size()).isEqualTo(2)
        assertThat(array.values().map { it.get("id").asString() }).containsExactly(newer.toString(), older.toString())
        val first = array.get(0)
        assertThat(first.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder(
                "id", "customer_id", "status", "items", "total_minor", "created_at", "paid_at",
            )
        assertThat(first.get("customer_id").asString()).isEqualTo("roman")
        assertThat(first.get("status").asString()).isEqualTo("PAID")
        assertThat(first.get("total_minor").asLong()).isEqualTo(8000)
        assertThat(first.get("items").size()).isEqualTo(1)
        val item = first.get("items").get(0)
        assertThat(item.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder("title", "amount_minor")
        assertThat(item.get("title").asString()).isNotBlank()
        assertThat(item.get("amount_minor").asLong()).isEqualTo(8000)
        assertThat(first.get("paid_at").isNull).isFalse()

        val single = mockMvc.get("/api/orders/$older") { header("X-Customer-Id", "roman") }.andReturn()
        assertThat(single.response.status).isEqualTo(200)
        val node = JSON.readTree(single.response.contentAsString)
        assertThat(node.get("id").asString()).isEqualTo(older.toString())
        assertThat(node.get("status").asString()).isEqualTo("NEW")
        assertThat(node.get("paid_at").isNull).isTrue()
        assertThat(node.get("created_at").asString()).isEqualTo("2026-12-20T10:00:00Z")

        val foreign = mockMvc.get("/api/orders/$older") { header("X-Customer-Id", "alice") }.andReturn()
        assertThat(foreign.response.status).isEqualTo(404)
        val foreignNode = JSON.readTree(foreign.response.contentAsString)
        assertThat(foreignNode.get("code").asString()).isEqualTo("ORDER_NOT_FOUND")
        assertThat(foreignNode.get("details").get("order_id").asString()).isEqualTo(older.toString())

        val missing = mockMvc.get("/api/orders/999999") { header("X-Customer-Id", "roman") }.andReturn()
        assertThat(missing.response.status).isEqualTo(404)
        assertThat(JSON.readTree(missing.response.contentAsString).get("code").asString())
            .isEqualTo("ORDER_NOT_FOUND")

        val nonNumeric = mockMvc.get("/api/orders/not-a-number") { header("X-Customer-Id", "roman") }.andReturn()
        assertThat(nonNumeric.response.status).isEqualTo(404)
        assertThat(JSON.readTree(nonNumeric.response.contentAsString).get("code").asString())
            .isEqualTo("ORDER_NOT_FOUND")

        val noHeader = mockMvc.get("/api/orders").andReturn()
        assertThat(noHeader.response.status).isEqualTo(400)
        assertThat(JSON.readTree(noHeader.response.contentAsString).get("code").asString())
            .isEqualTo("CUSTOMER_HEADER_REQUIRED")

        val unknownCustomer = mockMvc.get("/api/orders") { header("X-Customer-Id", "nobody") }.andReturn()
        assertThat(unknownCustomer.response.status).isEqualTo(404)
        assertThat(JSON.readTree(unknownCustomer.response.contentAsString).get("code").asString())
            .isEqualTo("CUSTOMER_NOT_FOUND")
        assertBalanceInvariant()
    }

    @Test
    fun `оплата уже оплаченного заказа — 409 ORDER_ALREADY_PAID, баланс не меняется`() {
        fundCustomer("roman", 10_000)
        val orderId = insertOrder("roman", 8_000)

        val first = pay("roman", orderId, "key-${UUID.randomUUID()}")
        assertThat(first.response.status).isEqualTo(201)
        assertThat(balanceOf("roman")).isEqualTo(2_000)

        val second = pay("roman", orderId, "key-${UUID.randomUUID()}")
        assertThat(second.response.status).isEqualTo(409)
        val node = JSON.readTree(second.response.contentAsString)
        assertThat(node.get("code").asString()).isEqualTo("ORDER_ALREADY_PAID")
        assertThat(node.get("details").get("order_id").asString()).isEqualTo(orderId.toString())

        assertThat(balanceOf("roman")).isEqualTo(2_000)
        assertThat(count("payments")).isEqualTo(1)
        assertThat(count("ledger_entries")).isEqualTo(2)
        assertBalanceInvariant()
    }

    @Test
    fun `ключ идемпотентности нельзя переиспользовать для другого заказа — 409 IDEMPOTENCY_KEY_REUSED`() {
        fundCustomer("roman", 10_000)
        val firstOrder = insertOrder("roman", 3_000)
        val secondOrder = insertOrder("roman", 2_000)
        val key = "key-${UUID.randomUUID()}"

        assertThat(pay("roman", firstOrder, key).response.status).isEqualTo(201)

        val reused = pay("roman", secondOrder, key)
        assertThat(reused.response.status).isEqualTo(409)
        assertThat(JSON.readTree(reused.response.contentAsString).get("code").asString())
            .isEqualTo("IDEMPOTENCY_KEY_REUSED")
        assertThat(balanceOf("roman")).isEqualTo(7_000)
        assertThat(count("payments")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `оплата чужого заказа — 404, без заголовков и ключа — 400, без списаний`() {
        fundCustomer("roman", 10_000)
        insertCustomer("alice", "Алиса", "А")
        val orderId = insertOrder("roman", 8_000)

        val foreign = pay("alice", orderId, "key-${UUID.randomUUID()}")
        assertThat(foreign.response.status).isEqualTo(404)
        assertThat(JSON.readTree(foreign.response.contentAsString).get("code").asString())
            .isEqualTo("ORDER_NOT_FOUND")

        val missingOrder = pay("roman", 999_999, "key-${UUID.randomUUID()}")
        assertThat(missingOrder.response.status).isEqualTo(404)

        val nonNumeric = pay("roman", "not-a-number", "key-${UUID.randomUUID()}")
        assertThat(nonNumeric.response.status).isEqualTo(404)

        val noHeader = mockMvc.post("/api/orders/$orderId/payment") {
            header("Idempotency-Key", "key-without-customer")
        }.andReturn()
        assertThat(noHeader.response.status).isEqualTo(400)
        assertThat(JSON.readTree(noHeader.response.contentAsString).get("code").asString())
            .isEqualTo("CUSTOMER_HEADER_REQUIRED")

        val noKey = mockMvc.post("/api/orders/$orderId/payment") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(noKey.response.status).isEqualTo(400)
        assertThat(JSON.readTree(noKey.response.contentAsString).get("code").asString())
            .isEqualTo("IDEMPOTENCY_KEY_REQUIRED")

        assertThat(balanceOf("roman")).isEqualTo(10_000)
        assertThat(count("payments")).isEqualTo(0)
        assertBalanceInvariant()
    }

    private fun pay(customerId: String, orderId: Any, key: String): MvcResult =
        mockMvc.post("/api/orders/$orderId/payment") {
            header("X-Customer-Id", customerId)
            header("Idempotency-Key", key)
        }.andReturn()

    private fun balanceOf(customerId: String): Long = jdbc.sql(
        "SELECT balance_minor FROM accounts WHERE customer_id = :customer_id",
    )
        .param("customer_id", customerId)
        .query(Long::class.java)
        .single()

    private fun count(table: String): Long =
        jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
