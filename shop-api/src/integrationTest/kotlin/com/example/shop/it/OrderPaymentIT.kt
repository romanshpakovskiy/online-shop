package com.example.shop.it

import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Сценарий 3.3 architecture.md: оплата заказов с внутреннего баланса через
 * настоящий HTTP, одновременные оплаты по общему барьеру, отказ из-за нехватки
 * средств с сохранением попытки (AC-09, AC-10, AC-11, ADR-0002).
 */
internal class OrderPaymentIT : IntegrationTestBase() {

    @Test
    fun `AC-09 — оплата списывает, повтор ключа не списывает второй раз`() {
        fundCustomer("roman", 10_000)
        val orderId = insertOrder("roman", 8_000)
        val key = "key-${UUID.randomUUID()}"

        val first = shop.payOrder("roman", orderId.toString(), key)
        assertThat(first.status).isEqualTo(201)
        val paid = first.json()
        assertThat(paid.get("id").asString()).isEqualTo(orderId.toString())
        assertThat(paid.get("customer_id").asString()).isEqualTo("roman")
        assertThat(paid.get("status").asString()).isEqualTo("PAID")
        assertThat(paid.get("total_minor").asLong()).isEqualTo(8_000)
        val paidAt = Instant.parse(paid.get("paid_at").asString())

        assertThat(balanceOf("roman")).isEqualTo(2_000)
        assertThat(paymentStatuses("roman")).containsExactly("SUCCEEDED")
        assertThat(ledgerForOrderPayments("roman"))
            .containsExactly(Triple("ORDER_PAYMENT", -8_000L, 2_000L))

        val history = shop.history("roman")
        assertThat(history.status).isEqualTo(200)
        val historyItem = history.json().get("items").values()
            .single { it.get("order_id").asString() == orderId.toString() }
        assertThat(historyItem.get("status").asString()).isEqualTo("SUCCEEDED")
        assertThat(historyItem.get("amount_minor").asLong()).isEqualTo(8_000)
        assertThat(historyItem.get("balance_after_minor").asLong()).isEqualTo(2_000)

        val repeated = shop.payOrder("roman", orderId.toString(), key)
        assertThat(repeated.status).isEqualTo(200)
        assertThat(repeated.json().get("id").asString()).isEqualTo(orderId.toString())
        assertThat(repeated.json().get("status").asString()).isEqualTo("PAID")
        assertThat(Instant.parse(repeated.json().get("paid_at").asString())).isEqualTo(paidAt)
        assertThat(balanceOf("roman")).isEqualTo(2_000)
        assertThat(paymentStatuses("roman")).containsExactly("SUCCEEDED")
        assertThat(ledgerForOrderPayments("roman")).hasSize(1)
        assertBalanceInvariant()
    }

    @Test
    @DisplayName("AC-10 — две одновременные оплаты: ровно одна успешна")
    fun `AC-10 — две одновременные оплаты, ровно одна успешна`() {
        val rounds = 20
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) { round ->
                val customerId = "race-$round"
                fundCustomer(customerId, 10_000)
                val firstOrder = insertOrder(customerId, 8_000)
                val secondOrder = insertOrder(customerId, 8_000)
                val barrier = CyclicBarrier(2)

                val results = listOf(firstOrder, secondOrder).map { orderId ->
                    executor.submit(
                        Callable {
                            barrier.await(5, TimeUnit.SECONDS)
                            shop.payOrder(customerId, orderId.toString(), "key-$customerId-${UUID.randomUUID()}")
                        },
                    )
                }.map { it.get(20, TimeUnit.SECONDS) }

                assertThat(results.map { it.status }.sorted())
                    .describedAs("раунд $round: ровно одна оплата успешна, вторая отклонена")
                    .containsExactly(201, 409)

                val declined = results.single { it.status == 409 }
                val declinedNode = declined.json()
                assertThat(declinedNode.get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")
                assertThat(declinedNode.get("details").get("missing_minor").asLong()).isEqualTo(6_000)
                assertThat(declinedNode.get("details").get("available_minor").asLong()).isEqualTo(2_000)

                val accepted = results.single { it.status == 201 }
                assertThat(accepted.json().get("status").asString()).isEqualTo("PAID")

                assertThat(balanceOf(customerId)).isEqualTo(2_000)
                assertThat(orderStatuses(customerId)).containsExactlyInAnyOrder("PAID", "NEW")
                assertThat(paymentStatuses(customerId)).containsExactlyInAnyOrder("SUCCEEDED", "DECLINED")
                assertThat(ledgerForOrderPayments(customerId))
                    .containsExactly(Triple("ORDER_PAYMENT", -8_000L, 2_000L))
                assertThat(shopCount("orders")).isGreaterThanOrEqualTo(2L)
            }
        } finally {
            executor.shutdownNow()
        }
        assertBalanceInvariant()
    }

    @Test
    fun `AC-11 — в обработке не входит в доступное, недостающая сумма верна`() {
        fundCustomer("roman", 3_000)
        val pendingTopup = shop.createTopup("roman", "pending-key", 5_000, method = "GOOGLE_PAY")
        assertThat(pendingTopup.status).isEqualTo(201)
        assertThat(pendingTopup.json().get("status").asString()).isEqualTo("PROCESSING")
        val orderId = insertOrder("roman", 6_000)

        val account = shop.account("roman")
        assertThat(account.status).isEqualTo(200)
        assertThat(account.json().get("available_minor").asLong()).isEqualTo(3_000)
        assertThat(account.json().get("pending_minor").asLong()).isEqualTo(5_000)

        val declined = shop.payOrder("roman", orderId.toString(), "declined-key")
        assertThat(declined.status).isEqualTo(409)
        val error = declined.json()
        assertThat(error.get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")
        val details = error.get("details")
        assertThat(details.get("order_id").asString()).isEqualTo(orderId.toString())
        assertThat(details.get("missing_minor").asLong()).isEqualTo(3_000)
        assertThat(details.get("available_minor").asLong()).isEqualTo(3_000)
        assertThat(details.get("total_minor").asLong()).isEqualTo(6_000)

        assertThat(balanceOf("roman")).isEqualTo(3_000)
        assertThat(orderStatuses("roman")).containsExactly("NEW")
        assertThat(paymentStatuses("roman")).containsExactly("DECLINED")
        assertThat(ledgerForOrderPayments("roman")).isEmpty()

        val order = shop.order("roman", orderId.toString())
        assertThat(order.status).isEqualTo(200)
        assertThat(order.json().get("status").asString()).isEqualTo("NEW")
        assertThat(order.json().get("paid_at").isNull).isTrue()

        val history = shop.history("roman")
        assertThat(history.status).isEqualTo(200)
        val declinedItem = history.json().get("items").values()
            .single { it.get("order_id").asString() == orderId.toString() }
        assertThat(declinedItem.get("type").asString()).isEqualTo("ORDER_PAYMENT")
        assertThat(declinedItem.get("status").asString()).isEqualTo("DECLINED")
        assertThat(declinedItem.get("amount_minor").asLong()).isEqualTo(6_000)
        assertThat(declinedItem.get("balance_after_minor").isNull).isTrue()
        assertThat(history.json().get("available_minor").asLong()).isEqualTo(3_000)
        assertThat(history.json().get("pending_minor").asLong()).isEqualTo(5_000)
        assertBalanceInvariant()
    }

    private fun orderStatuses(customerId: String): List<String> = shopJdbc.sql(
        "SELECT status FROM orders WHERE customer_id = :customer_id ORDER BY id",
    )
        .param("customer_id", customerId)
        .query { rs, _ -> rs.getString("status").orEmpty() }
        .list()

    private fun paymentStatuses(customerId: String): List<String> = shopJdbc.sql(
        "SELECT status FROM payments WHERE customer_id = :customer_id ORDER BY id",
    )
        .param("customer_id", customerId)
        .query { rs, _ -> rs.getString("status").orEmpty() }
        .list()

    private fun ledgerForOrderPayments(customerId: String): List<Triple<String, Long, Long>> = shopJdbc.sql(
        """
        SELECT entry_type, amount_minor, balance_after_minor
          FROM ledger_entries
         WHERE customer_id = :customer_id AND entry_type = 'ORDER_PAYMENT'
         ORDER BY id
        """.trimIndent(),
    )
        .param("customer_id", customerId)
        .query { rs, _ ->
            Triple(rs.getString("entry_type"), rs.getLong("amount_minor"), rs.getLong("balance_after_minor"))
        }
        .list()
}
