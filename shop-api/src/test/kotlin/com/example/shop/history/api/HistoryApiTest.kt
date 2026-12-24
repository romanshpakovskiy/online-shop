package com.example.shop.history.api

import com.example.shop.support.OrderHistoryTestSupport
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/** GET /api/history: AC-12, фильтры, курсор, restored_30d и границы запроса. */
internal class HistoryApiTest : OrderHistoryTestSupport() {

    @Test
    @Suppress("LongMethod") // линейный сценарий AC-12 с проверкой всех полей операций
    fun `AC-12 — история показывает остаток после каждой операции`() {
        val now = Instant.now()
        insertCustomer("roman", "Роман", "Р", balanceMinor = 15_000)
        val runId = insertReconciliationRun(now.minusSeconds(7_200))
        val restoredId = insertRestoredTopup(
            customerId = "roman",
            amountMinor = 15_000,
            runId = runId,
            createdAt = now.minusSeconds(10_800),
            creditedAt = now.minusSeconds(7_200),
        )
        insertTopupLedger("roman", restoredId, 15_000, 15_000, now.minusSeconds(7_200))

        val processingId = insertTopup("roman", "processing-1", 5_000, "PROCESSING", method = "GOOGLE_PAY")
        jdbc.sql("UPDATE topups SET created_at = :at WHERE id = :id")
            .param("at", dbTime(now.minusSeconds(3_600)))
            .param("id", processingId)
            .update()
        val failedId = insertTopup("roman", "failed-1", 3_000, "FAILED", method = "APPLE_PAY")
        jdbc.sql("UPDATE topups SET created_at = :at, failed_at = :at WHERE id = :id")
            .param("at", dbTime(now.minusSeconds(1_800)))
            .param("id", failedId)
            .update()

        val paidOrder = insertOrder("roman", 5_000, createdAt = now.minusSeconds(1_200))
        val declinedOrder = insertOrder("roman", 12_000, createdAt = now.minusSeconds(600))
        assertThat(pay("roman", paidOrder, "key-${UUID.randomUUID()}").response.status).isEqualTo(201)
        assertThat(pay("roman", declinedOrder, "key-${UUID.randomUUID()}").response.status).isEqualTo(409)

        val result = history("roman")
        assertThat(result.response.status).isEqualTo(200)
        val page = JSON.readTree(result.response.contentAsString)
        assertThat(page.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder(
                "available_minor", "pending_minor", "restored_30d", "items", "next_cursor",
            )
        assertThat(page.get("available_minor").asLong()).isEqualTo(10_000)
        assertThat(page.get("pending_minor").asLong()).isEqualTo(5_000)
        val restored30d = page.get("restored_30d")
        assertThat(restored30d.get("count").asLong()).isEqualTo(1)
        assertThat(restored30d.get("amount_minor").asLong()).isEqualTo(15_000)
        assertThat(page.get("next_cursor").isNull).isTrue()

        val items = page.get("items")
        assertThat(items.size()).isEqualTo(5)
        for (item in items) {
            assertThat(item.properties().asSequence().map { it.key }.toSet())
                .containsExactlyInAnyOrder(
                    "id", "type", "title", "method", "status", "amount_minor", "balance_after_minor",
                    "restored", "restored_at", "reconciliation_run_id", "topup_id", "order_id", "occurred_at",
                )
            assertThat(item.has("balance_after_minor")).isTrue()
        }

        val restored = items.single { item ->
            item.get("type").asString() == "TOPUP" &&
                item.get("topup_id").asString() == restoredId.toString()
        }
        assertThat(restored.get("title").asString()).isEqualTo("Пополнение №$restoredId")
        assertThat(restored.get("status").asString()).isEqualTo("CREDITED")
        assertThat(restored.get("method").asString()).isEqualTo("CARD")
        assertThat(restored.get("amount_minor").asLong()).isEqualTo(15_000)
        assertThat(restored.get("balance_after_minor").asLong()).isEqualTo(15_000)
        assertThat(restored.get("restored").asBoolean()).isTrue()
        assertThat(restored.get("restored_at").isNull).isFalse()
        assertThat(restored.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())
        assertThat(restored.get("order_id").isNull).isTrue()
        assertThat(restored.get("occurred_at").asString()).isNotBlank()

        val processing = items.single { it.get("topup_id").asString() == processingId.toString() }
        assertThat(processing.get("status").asString()).isEqualTo("PROCESSING")
        assertThat(processing.get("method").asString()).isEqualTo("GOOGLE_PAY")
        assertThat(processing.get("amount_minor").asLong()).isEqualTo(5_000)
        assertThat(processing.get("balance_after_minor").isNull).isTrue()
        assertThat(processing.get("restored").asBoolean()).isFalse()
        assertThat(processing.get("restored_at").isNull).isTrue()

        val failed = items.single { it.get("topup_id").asString() == failedId.toString() }
        assertThat(failed.get("status").asString()).isEqualTo("FAILED")
        assertThat(failed.get("amount_minor").asLong()).isEqualTo(3_000)
        assertThat(failed.get("balance_after_minor").isNull).isTrue()
        assertThat(failed.get("restored").asBoolean()).isFalse()

        val succeeded = items.single { it.get("order_id").asString() == paidOrder.toString() }
        assertThat(succeeded.get("type").asString()).isEqualTo("ORDER_PAYMENT")
        assertThat(succeeded.get("title").asString()).isEqualTo("Заказ №$paidOrder")
        assertThat(succeeded.get("method").isNull).isTrue()
        assertThat(succeeded.get("status").asString()).isEqualTo("SUCCEEDED")
        assertThat(succeeded.get("amount_minor").asLong()).isEqualTo(5_000)
        assertThat(succeeded.get("balance_after_minor").asLong()).isEqualTo(10_000)
        assertThat(succeeded.get("restored").asBoolean()).isFalse()
        assertThat(succeeded.get("restored_at").isNull).isTrue()
        assertThat(succeeded.get("reconciliation_run_id").isNull).isTrue()
        assertThat(succeeded.get("topup_id").isNull).isTrue()

        val declined = items.single { it.get("order_id").asString() == declinedOrder.toString() }
        assertThat(declined.get("type").asString()).isEqualTo("ORDER_PAYMENT")
        assertThat(declined.get("title").asString()).isEqualTo("Заказ №$declinedOrder")
        assertThat(declined.get("method").isNull).isTrue()
        assertThat(declined.get("status").asString()).isEqualTo("DECLINED")
        assertThat(declined.get("amount_minor").asLong()).isEqualTo(12_000)
        assertThat(declined.get("balance_after_minor").isNull).isTrue()
        assertThat(declined.get("restored").asBoolean()).isFalse()

        val occurred = items.values().map { Instant.parse(it.get("occurred_at").asString()) }
        assertThat(occurred.zipWithNext().all { (newer, older) -> !newer.isBefore(older) }).isTrue()
        assertBalanceInvariant()
    }

    @Test
    @Suppress("LongMethod") // один сценарий: фильтры типа и периода плюс курсорные страницы
    fun `фильтры type, from, to и курсор отдают страницы без потерь и дублей`() {
        insertCustomer("roman", "Роман", "Р")
        val first = insertTopupAt("roman", "t1", 1_000, "PROCESSING", Instant.parse("2026-12-01T10:00:00Z"))
        val second = insertTopupAt("roman", "t2", 1_000, "FAILED", Instant.parse("2026-12-02T10:00:00Z"))
        val third = insertTopupAt("roman", "t3", 1_000, "PROCESSING", Instant.parse("2026-12-03T10:00:00Z"))
        val orderId = insertOrder("roman", 1_000, createdAt = Instant.parse("2026-12-04T10:00:00Z"))
        val declinedPayment = insertDeclinedPayment(
            customerId = "roman",
            orderId = orderId,
            amountMinor = 1_000,
            at = Instant.parse("2026-12-04T10:00:00Z"),
        )
        val fourth = insertTopupAt("roman", "t5", 1_000, "PROCESSING", Instant.parse("2026-12-05T10:00:00Z"))

        val topups = history("roman") { param("type", "TOPUP") }.response
        assertThat(topups.status).isEqualTo(200)
        val topupItems = JSON.readTree(topups.contentAsString).get("items")
        assertThat(topupItems.size()).isEqualTo(4)
        assertThat(topupItems.values().map { it.get("topup_id").asString() })
            .containsExactly(fourth.toString(), third.toString(), second.toString(), first.toString())

        val orders = history("roman") { param("type", "ORDER_PAYMENT") }.response
        assertThat(orders.status).isEqualTo(200)
        val orderItems = JSON.readTree(orders.contentAsString).get("items")
        assertThat(orderItems.size()).isEqualTo(1)
        val orderItem = orderItems.get(0)
        assertThat(orderItem.get("id").asString()).isEqualTo("p-$declinedPayment")
        assertThat(orderItem.get("title").asString()).isEqualTo("Заказ №$orderId")
        assertThat(orderItem.get("status").asString()).isEqualTo("DECLINED")
        assertThat(orderItem.get("method").isNull).isTrue()
        assertThat(orderItem.get("balance_after_minor").isNull).isTrue()
        assertThat(orderItem.get("order_id").asString()).isEqualTo(orderId.toString())
        assertThat(orderItem.get("topup_id").isNull).isTrue()

        val ranged = history("roman") {
            param("from", "2026-12-02T10:00:00Z")
            param("to", "2026-12-04T10:00:00Z")
        }.response
        assertThat(ranged.status).isEqualTo(200)
        val rangedItems = JSON.readTree(ranged.contentAsString).get("items")
        assertThat(rangedItems.values().map { it.get("occurred_at").asString() })
            .containsExactly(
                "2026-12-04T10:00:00Z",
                "2026-12-03T10:00:00Z",
                "2026-12-02T10:00:00Z",
            )

        val pageOne = JSON.readTree(history("roman") { param("limit", "2") }.response.contentAsString)
        assertThat(pageOne.get("items").size()).isEqualTo(2)
        val cursorOne = pageOne.get("next_cursor").asString()
        assertThat(cursorOne).isNotBlank()
        val pageTwo = JSON.readTree(
            history("roman") {
                param("limit", "2")
                param("cursor", cursorOne)
            }.response.contentAsString,
        )
        assertThat(pageTwo.get("items").size()).isEqualTo(2)
        val cursorTwo = pageTwo.get("next_cursor").asString()
        assertThat(cursorTwo).isNotBlank()
        val pageThree = JSON.readTree(
            history("roman") {
                param("limit", "2")
                param("cursor", cursorTwo)
            }.response.contentAsString,
        )
        assertThat(pageThree.get("items").size()).isEqualTo(1)
        assertThat(pageThree.get("next_cursor").isNull).isTrue()

        val allItems = listOf(pageOne, pageTwo, pageThree)
            .flatMap { page -> page.get("items").values().map { it } }
        assertThat(allItems.map { it.get("id").asString() }).doesNotHaveDuplicates()
        assertThat(allItems).hasSize(5)
        val occurred = allItems.map { Instant.parse(it.get("occurred_at").asString()) }
        assertThat(occurred.zipWithNext().all { (newer, older) -> !newer.isBefore(older) }).isTrue()
        assertBalanceInvariant()
    }

    @Test
    fun `неверные фильтры и отсутствие покупателя дают стабильные ошибки`() {
        insertCustomer("roman", "Роман", "Р")

        val badType = history("roman") { param("type", "UNKNOWN") }.response
        assertThat(badType.status).isEqualTo(400)
        assertThat(errorCode(badType)).isEqualTo("INVALID_REQUEST")
        assertThat(errorField(badType)).isEqualTo("type")

        val badFrom = history("roman") { param("from", "not-a-date") }.response
        assertThat(badFrom.status).isEqualTo(400)
        assertThat(errorField(badFrom)).isEqualTo("from")

        val badTo = history("roman") { param("to", "not-a-date") }.response
        assertThat(badTo.status).isEqualTo(400)
        assertThat(errorField(badTo)).isEqualTo("to")

        val zeroLimit = history("roman") { param("limit", "0") }.response
        assertThat(zeroLimit.status).isEqualTo(400)
        assertThat(errorField(zeroLimit)).isEqualTo("limit")

        val hugeLimit = history("roman") { param("limit", "101") }.response
        assertThat(hugeLimit.status).isEqualTo(400)
        assertThat(errorField(hugeLimit)).isEqualTo("limit")

        val textLimit = history("roman") { param("limit", "abc") }.response
        assertThat(textLimit.status).isEqualTo(400)
        assertThat(errorField(textLimit)).isEqualTo("limit")

        val badCursor = history("roman") { param("cursor", "not-a-cursor") }.response
        assertThat(badCursor.status).isEqualTo(400)
        assertThat(errorField(badCursor)).isEqualTo("cursor")

        val noHeader = mockMvc.get("/api/history").andReturn()
        assertThat(noHeader.response.status).isEqualTo(400)
        assertThat(errorCode(noHeader.response)).isEqualTo("CUSTOMER_HEADER_REQUIRED")

        val unknown = history("nobody").response
        assertThat(unknown.status).isEqualTo(404)
        assertThat(errorCode(unknown)).isEqualTo("CUSTOMER_NOT_FOUND")
        assertBalanceInvariant()
    }

    @Test
    fun `restored_30d считает только восстановленные сверкой за последние 30 дней`() {
        val now = Instant.now()
        insertCustomer("roman", "Роман", "Р", balanceMinor = 10_000)
        val runId = insertReconciliationRun(now.minus(Duration.ofDays(31)))
        val oldAt = now.minus(Duration.ofDays(31))
        val newAt = now.minus(Duration.ofDays(2))
        val oldTopup = insertRestoredTopup("roman", 3_000, runId, oldAt.minusSeconds(60), oldAt)
        val newTopup = insertRestoredTopup("roman", 7_000, runId, newAt.minusSeconds(60), newAt)
        insertTopupLedger("roman", oldTopup, 3_000, 3_000, oldAt)
        insertTopupLedger("roman", newTopup, 7_000, 10_000, newAt)

        val page = JSON.readTree(history("roman").response.contentAsString)
        assertThat(page.get("available_minor").asLong()).isEqualTo(10_000)
        val restored30d = page.get("restored_30d")
        assertThat(restored30d.get("count").asLong()).isEqualTo(1)
        assertThat(restored30d.get("amount_minor").asLong()).isEqualTo(7_000)
        val items = page.get("items")
        assertThat(items.size()).isEqualTo(2)
        assertThat(items.values().all { it.get("restored").asBoolean() }).isTrue()
        assertThat(items.single { it.get("topup_id").asString() == newTopup.toString() }
            .get("restored_at").asString()).isNotBlank()
        assertBalanceInvariant()
    }

    private fun pay(customerId: String, orderId: Long, key: String): MvcResult =
        mockMvc.post("/api/orders/$orderId/payment") {
            header("X-Customer-Id", customerId)
            header("Idempotency-Key", key)
        }.andReturn()

    private fun history(
        customerId: String,
        configure: MockHttpServletRequestDsl.() -> Unit = {},
    ): MvcResult =
        mockMvc.get("/api/history") {
            header("X-Customer-Id", customerId)
            configure()
        }.andReturn()

    private fun insertTopupAt(
        customerId: String,
        key: String,
        amountMinor: Long,
        status: String,
        createdAt: Instant,
    ): Long {
        val id = insertTopup(customerId, key, amountMinor, status)
        jdbc.sql(
            """
            UPDATE topups
               SET created_at = :created_at,
                   failed_at = CASE WHEN :status = 'FAILED' THEN :created_at ELSE failed_at END
             WHERE id = :id
            """.trimIndent(),
        )
            .param("created_at", dbTime(createdAt))
            .param("status", status)
            .param("id", id)
            .update()
        return id
    }

    private fun insertDeclinedPayment(
        customerId: String,
        orderId: Long,
        amountMinor: Long,
        at: Instant,
    ): Long = jdbc.sql(
        """
        INSERT INTO payments (order_id, customer_id, idempotency_key, amount_minor, status, created_at)
        VALUES (:order_id, :customer_id, :idempotency_key, :amount_minor, 'DECLINED', :created_at)
        RETURNING id
        """.trimIndent(),
    )
        .param("order_id", orderId)
        .param("customer_id", customerId)
        .param("idempotency_key", "declined-${UUID.randomUUID()}")
        .param("amount_minor", amountMinor)
        .param("created_at", dbTime(at))
        .query(Long::class.java)
        .single()

    private fun errorCode(response: MockHttpServletResponse): String =
        JSON.readTree(response.contentAsString).get("code").asString()

    private fun errorField(response: MockHttpServletResponse): String =
        JSON.readTree(response.contentAsString).get("details").get("field").asString()

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
