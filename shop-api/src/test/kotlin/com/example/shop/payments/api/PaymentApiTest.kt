package com.example.shop.payments.api

import com.example.shop.support.OrderHistoryTestSupport
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/** Оплата заказа с внутреннего баланса: AC-09, AC-10, AC-11 (ADR-0002). */
internal class PaymentApiTest : OrderHistoryTestSupport() {

    @Test
    fun `AC-09 — оплата списывает, повтор ключа не списывает второй раз`() {
        fundCustomer("roman", 10_000)
        val orderId = insertOrder("roman", 8_000)
        val key = "key-${UUID.randomUUID()}"

        val first = pay("roman", orderId, key)
        assertThat(first.response.status).isEqualTo(201)
        val paid = JSON.readTree(first.response.contentAsString)
        assertThat(paid.get("id").asString()).isEqualTo(orderId.toString())
        assertThat(paid.get("customer_id").asString()).isEqualTo("roman")
        assertThat(paid.get("status").asString()).isEqualTo("PAID")
        assertThat(paid.get("total_minor").asLong()).isEqualTo(8_000)
        assertThat(paid.get("paid_at").isNull).isFalse()
        val paidAt = paid.get("paid_at").asString()

        assertThat(balanceOf("roman")).isEqualTo(2_000)
        assertThat(count("payments")).isEqualTo(1)
        val payment = jdbc.sql("SELECT order_id, amount_minor, status FROM payments")
            .query { rs, _ -> Triple(rs.getLong("order_id"), rs.getLong("amount_minor"), rs.getString("status")) }
            .single()
        assertThat(payment).isEqualTo(Triple(orderId, 8_000L, "SUCCEEDED"))
        val ledger = jdbc.sql(
            """
            SELECT entry_type, amount_minor, balance_after_minor
              FROM ledger_entries
             WHERE entry_type = 'ORDER_PAYMENT'
            """.trimIndent(),
        )
            .query { rs, _ ->
                Triple(rs.getString("entry_type"), rs.getLong("amount_minor"), rs.getLong("balance_after_minor"))
            }
            .single()
        assertThat(ledger).isEqualTo(Triple("ORDER_PAYMENT", -8_000L, 2_000L))
        val orderStatus = jdbc.sql("SELECT status FROM orders WHERE id = :id")
            .param("id", orderId)
            .query(String::class.java)
            .single()
        assertThat(orderStatus).isEqualTo("PAID")

        val repeated = pay("roman", orderId, key)
        assertThat(repeated.response.status).isEqualTo(200)
        val repeatedNode = JSON.readTree(repeated.response.contentAsString)
        assertThat(repeatedNode.get("id").asString()).isEqualTo(orderId.toString())
        assertThat(repeatedNode.get("status").asString()).isEqualTo("PAID")
        assertThat(repeatedNode.get("paid_at").asString()).isEqualTo(paidAt)

        assertThat(balanceOf("roman")).isEqualTo(2_000)
        assertThat(count("payments")).isEqualTo(1)
        assertThat(countLedger("ORDER_PAYMENT")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    @DisplayName("AC-10 — две одновременные оплаты: ровно одна успешна")
    fun `AC-10 — две одновременные оплаты — ровно одна успешна`() {
        val rounds = 20
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) { round ->
                val customerId = "race-$round"
                fundCustomer(customerId, 10_000)
                val firstOrder = insertOrder(customerId, 8_000)
                val secondOrder = insertOrder(customerId, 8_000)
                val barrier = CyclicBarrier(2)
                val firstKey = "key-$customerId-a-${UUID.randomUUID()}"
                val secondKey = "key-$customerId-b-${UUID.randomUUID()}"

                val firstFuture = executor.submit(
                    Callable {
                        barrier.await(5, TimeUnit.SECONDS)
                        pay(customerId, firstOrder, firstKey)
                    },
                )
                val secondFuture = executor.submit(
                    Callable {
                        barrier.await(5, TimeUnit.SECONDS)
                        pay(customerId, secondOrder, secondKey)
                    },
                )
                val results = listOf(
                    firstFuture.get(15, TimeUnit.SECONDS),
                    secondFuture.get(15, TimeUnit.SECONDS),
                )
                val statuses = results.map { it.response.status }.sorted()
                assertThat(statuses)
                    .describedAs("раунд $round: ровно одна оплата успешна, вторая отклонена")
                    .containsExactly(201, 409)

                val declined = results.single { it.response.status == 409 }
                val declinedNode = JSON.readTree(declined.response.contentAsString)
                assertThat(declinedNode.get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")
                assertThat(declinedNode.get("details").get("missing_minor").asLong()).isEqualTo(6_000)

                val accepted = results.single { it.response.status == 201 }
                assertThat(JSON.readTree(accepted.response.contentAsString).get("status").asString())
                    .isEqualTo("PAID")

                assertThat(balanceOf(customerId)).isEqualTo(2_000)
                assertThat(orderStatuses(customerId)).containsExactlyInAnyOrder("PAID", "NEW")
                assertThat(paymentStatuses(customerId)).containsExactlyInAnyOrder("SUCCEEDED", "DECLINED")
                assertThat(countLedgerFor(customerId, "ORDER_PAYMENT")).isEqualTo(1)
                val ledgerBalance = jdbc.sql(
                    """
                    SELECT balance_after_minor FROM ledger_entries
                     WHERE customer_id = :customer_id AND entry_type = 'ORDER_PAYMENT'
                    """.trimIndent(),
                )
                    .param("customer_id", customerId)
                    .query(Long::class.java)
                    .single()
                assertThat(ledgerBalance).isEqualTo(2_000)
            }
        } finally {
            executor.shutdownNow()
        }
        assertBalanceInvariant()
    }

    @Test
    fun `две оплаты одного заказа разными ключами — одна успешна, вторая ORDER_ALREADY_PAID, списание одно`() {
        val rounds = 10
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) { round ->
                val customerId = "same-order-$round"
                fundCustomer(customerId, 20_000)
                val orderId = insertOrder(customerId, 8_000)
                val barrier = CyclicBarrier(2)
                val futures = listOf("a", "b").map { suffix ->
                    executor.submit(
                        Callable {
                            barrier.await(5, TimeUnit.SECONDS)
                            pay(customerId, orderId, "key-$customerId-$suffix-${UUID.randomUUID()}")
                        },
                    )
                }
                val results = futures.map { it.get(15, TimeUnit.SECONDS) }
                assertThat(results.map { it.response.status }.sorted())
                    .describedAs("раунд $round: один успех, второй получает уже оплаченный заказ")
                    .containsExactly(201, 409)
                val conflict = results.single { it.response.status == 409 }
                assertThat(JSON.readTree(conflict.response.contentAsString).get("code").asString())
                    .isEqualTo("ORDER_ALREADY_PAID")
                assertThat(balanceOf(customerId)).isEqualTo(12_000)
                assertThat(orderStatuses(customerId)).containsExactly("PAID")
                assertThat(paymentStatuses(customerId)).containsExactly("SUCCEEDED")
                assertThat(countLedgerFor(customerId, "ORDER_PAYMENT")).isEqualTo(1)
            }
        } finally {
            executor.shutdownNow()
        }
        assertBalanceInvariant()
    }

    @Test
    fun `повтор ключа в одновременных запросах возвращает тот же успех и списывает один раз`() {
        val rounds = 10
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) { round ->
                val customerId = "same-key-$round"
                fundCustomer(customerId, 20_000)
                val orderId = insertOrder(customerId, 8_000)
                val key = "same-$customerId-${UUID.randomUUID()}"
                val barrier = CyclicBarrier(2)
                val futures = List(2) {
                    executor.submit(
                        Callable {
                            barrier.await(5, TimeUnit.SECONDS)
                            pay(customerId, orderId, key)
                        },
                    )
                }
                val results = futures.map { it.get(15, TimeUnit.SECONDS) }
                assertThat(results.map { it.response.status }.sorted())
                    .describedAs("раунд $round: один новый успех и один повтор ключа")
                    .containsExactly(200, 201)
                assertThat(balanceOf(customerId)).isEqualTo(12_000)
                assertThat(countPayments(customerId)).isEqualTo(1)
                assertThat(countLedgerFor(customerId, "ORDER_PAYMENT")).isEqualTo(1)
                assertThat(orderStatuses(customerId)).containsExactly("PAID")
            }
        } finally {
            executor.shutdownNow()
        }
        assertBalanceInvariant()
    }

    @Test
    fun `AC-11 — в обработке не входит в доступное, недостающая сумма верна`() {
        fundCustomer("roman", 2_000)
        insertTopup("roman", "pending-topup", 5_000, "PROCESSING")
        val orderId = insertOrder("roman", 8_000)
        val key = "key-${UUID.randomUUID()}"

        mockMvc.get("/api/account") { header("X-Customer-Id", "roman") }.andExpect {
            status { isOk() }
            jsonPath("available_minor") { value(2_000) }
            jsonPath("pending_minor") { value(5_000) }
        }

        val declined = pay("roman", orderId, key)
        assertThat(declined.response.status).isEqualTo(409)
        val node = JSON.readTree(declined.response.contentAsString)
        assertThat(node.get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")
        assertThat(node.get("details").get("missing_minor").asLong()).isEqualTo(6_000)
        assertThat(node.get("details").get("available_minor").asLong()).isEqualTo(2_000)
        assertThat(node.get("details").get("total_minor").asLong()).isEqualTo(8_000)

        assertThat(balanceOf("roman")).isEqualTo(2_000)
        assertThat(orderStatuses("roman")).containsExactly("NEW")
        val payment = jdbc.sql("SELECT order_id, amount_minor, status FROM payments")
            .query { rs, _ -> Triple(rs.getLong("order_id"), rs.getLong("amount_minor"), rs.getString("status")) }
            .single()
        assertThat(payment).isEqualTo(Triple(orderId, 8_000L, "DECLINED"))
        assertThat(countLedger("ORDER_PAYMENT")).isEqualTo(0)

        val repeated = pay("roman", orderId, key)
        assertThat(repeated.response.status).isEqualTo(409)
        val repeatedNode = JSON.readTree(repeated.response.contentAsString)
        assertThat(repeatedNode.get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")
        assertThat(repeatedNode.get("details").get("missing_minor").asLong()).isEqualTo(6_000)
        assertThat(count("payments")).isEqualTo(1)
        assertThat(balanceOf("roman")).isEqualTo(2_000)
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

    private fun orderStatuses(customerId: String): List<String> = jdbc.sql(
        "SELECT status FROM orders WHERE customer_id = :customer_id",
    )
        .param("customer_id", customerId)
        .query { rs, _ -> requireNotNull(rs.getString("status")) }
        .list()

    private fun paymentStatuses(customerId: String): List<String> = jdbc.sql(
        "SELECT status FROM payments WHERE customer_id = :customer_id",
    )
        .param("customer_id", customerId)
        .query { rs, _ -> requireNotNull(rs.getString("status")) }
        .list()

    private fun count(table: String): Long =
        jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private fun countPayments(customerId: String): Long = jdbc.sql(
        "SELECT COUNT(*) FROM payments WHERE customer_id = :customer_id",
    )
        .param("customer_id", customerId)
        .query(Long::class.java)
        .single()

    private fun countLedger(entryType: String): Long = countLedgerFor(null, entryType)

    private fun countLedgerFor(customerId: String?, entryType: String): Long = jdbc.sql(
        """
        SELECT COUNT(*) FROM ledger_entries
         WHERE entry_type = :entry_type
           AND (CAST(:customer_id AS TEXT) IS NULL OR customer_id = CAST(:customer_id AS TEXT))
        """.trimIndent(),
    )
        .param("entry_type", entryType)
        .param("customer_id", customerId)
        .query(Long::class.java)
        .single()

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
