package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * История операций и список восстановленных на настоящих сценариях: пополнение
 * по вебхуку, восстановленное сверкой, оплата заказа, отклонённая попытка и
 * пополнение в обработке (AC-08, AC-12, docs/architecture.md §10–11).
 */
internal class HistoryIT : IntegrationTestBase() {

    @Test
    fun `AC-12 — история показывает остаток после каждой операции`() {
        insertCustomer("roman", "Роман", "Р")

        val webhookTopupId = createTopup("roman", 2000, "CARD")
        assertThat(shop.confirmTopup("roman", webhookTopupId).status).isEqualTo(200)
        awaitUntil("пополнение по вебхуку зачислено") {
            topupDb(webhookTopupId)?.takeIf { it.status == "CREDITED" && it.source == "WEBHOOK" }
        }

        operator.setWebhookDrop(true)
        val restoredTopupId = createTopup("roman", 3000, "CARD")
        assertThat(shop.confirmTopup("roman", restoredTopupId).status).isEqualTo(200)
        awaitUntil("операция восстановленного пополнения проведена моком") {
            val response = operator.operationByReference(restoredTopupId)
            response.json().takeIf { response.status == 200 && it.get("status").asString() == "SUCCESS" }
        }
        awaitUntil("потерянная доставка видна моком") {
            operator.deliveries(status = "DROPPED").json().get("items").values().singleOrNull { item ->
                item.get("reference").asString() == restoredTopupId && item.get("status").asString() == "DROPPED"
            }
        }
        assertThat(topupDb(restoredTopupId)?.status).isEqualTo("PROCESSING")
        val refreshed = shop.refreshTopup("roman", restoredTopupId)
        assertThat(refreshed.status).isEqualTo(200)
        assertThat(refreshed.json().get("status").asString()).isEqualTo("CREDITED")
        assertThat(refreshed.json().get("source").asString()).isEqualTo("RECONCILIATION")
        val runId = requireNotNull(refreshed.json().get("reconciliation_run_id").asString())
        val restoredRow = requireNotNull(topupDb(restoredTopupId))
        val restoredAt = requireNotNull(restoredRow.creditedAt)
        operator.setWebhookDrop(false)

        val paidOrderId = insertOrder("roman", 2000)
        val paid = shop.payOrder("roman", paidOrderId.toString(), "pay-${UUID.randomUUID()}")
        assertThat(paid.status).isEqualTo(201)
        val declinedOrderId = insertOrder("roman", 4000)
        val declined = shop.payOrder("roman", declinedOrderId.toString(), "pay-${UUID.randomUUID()}")
        assertThat(declined.status).isEqualTo(409)
        val pendingTopup = createTopup("roman", 1000, "GOOGLE_PAY")
        assertThat(pendingTopup).isNotBlank()

        val response = shop.history("roman")
        assertThat(response.status).isEqualTo(200)
        val page = response.json()
        assertThat(page.properties().asSequence().map { it.key }.toSet()).containsExactlyInAnyOrder(
            "available_minor", "pending_minor", "restored_30d", "items", "next_cursor",
        )
        assertThat(page.get("available_minor").asLong()).isEqualTo(3_000)
        assertThat(page.get("pending_minor").asLong()).isEqualTo(1_000)
        val restored30d = page.get("restored_30d")
        assertThat(restored30d.get("count").asLong()).isEqualTo(1)
        assertThat(restored30d.get("amount_minor").asLong()).isEqualTo(3_000)
        assertThat(page.get("next_cursor").isNull).isTrue()

        val items = page.get("items").values()
        assertThat(items).hasSize(5)
        items.forEach { item ->
            assertThat(item.properties().asSequence().map { it.key }.toSet()).containsExactlyInAnyOrder(
                "id", "type", "title", "method", "status", "amount_minor", "balance_after_minor",
                "restored", "restored_at", "reconciliation_run_id", "topup_id", "order_id", "occurred_at",
            )
            assertThat(item.get("occurred_at").asString()).isNotBlank()
        }
        val occurred = items.map { Instant.parse(it.get("occurred_at").asString()) }
        assertThat(occurred.zipWithNext().all { (newer, older) -> !newer.isBefore(older) }).isTrue()

        val restoredItem = items.single { it.get("topup_id").asString() == restoredTopupId }
        assertThat(restoredItem.get("type").asString()).isEqualTo("TOPUP")
        assertThat(restoredItem.get("title").asString()).isEqualTo("Пополнение №$restoredTopupId")
        assertThat(restoredItem.get("method").asString()).isEqualTo("CARD")
        assertThat(restoredItem.get("status").asString()).isEqualTo("CREDITED")
        assertThat(restoredItem.get("amount_minor").asLong()).isEqualTo(3_000)
        assertThat(restoredItem.get("balance_after_minor").asLong()).isEqualTo(5_000)
        assertThat(restoredItem.get("restored").asBoolean()).isTrue()
        assertThat(Instant.parse(restoredItem.get("restored_at").asString())).isEqualTo(restoredAt)
        assertThat(restoredItem.get("reconciliation_run_id").asString()).isEqualTo(runId)
        assertThat(restoredItem.get("order_id").isNull).isTrue()

        val webhookItem = items.single { it.get("topup_id").asString() == webhookTopupId }
        assertThat(webhookItem.get("status").asString()).isEqualTo("CREDITED")
        assertThat(webhookItem.get("method").asString()).isEqualTo("CARD")
        assertThat(webhookItem.get("amount_minor").asLong()).isEqualTo(2_000)
        assertThat(webhookItem.get("balance_after_minor").asLong()).isEqualTo(2_000)
        assertThat(webhookItem.get("restored").asBoolean()).isFalse()
        assertThat(webhookItem.get("restored_at").isNull).isTrue()
        assertThat(webhookItem.get("reconciliation_run_id").isNull).isTrue()

        val paidItem = items.single { it.get("order_id").asString() == paidOrderId.toString() }
        assertThat(paidItem.get("type").asString()).isEqualTo("ORDER_PAYMENT")
        assertThat(paidItem.get("title").asString()).isEqualTo("Заказ №$paidOrderId")
        assertThat(paidItem.get("method").isNull).isTrue()
        assertThat(paidItem.get("status").asString()).isEqualTo("SUCCEEDED")
        assertThat(paidItem.get("amount_minor").asLong()).isEqualTo(2_000)
        assertThat(paidItem.get("balance_after_minor").asLong()).isEqualTo(3_000)
        assertThat(paidItem.get("restored").asBoolean()).isFalse()
        assertThat(paidItem.get("topup_id").isNull).isTrue()

        val declinedItem = items.single { it.get("order_id").asString() == declinedOrderId.toString() }
        assertThat(declinedItem.get("type").asString()).isEqualTo("ORDER_PAYMENT")
        assertThat(declinedItem.get("status").asString()).isEqualTo("DECLINED")
        assertThat(declinedItem.get("amount_minor").asLong()).isEqualTo(4_000)
        assertThat(declinedItem.get("balance_after_minor").isNull).isTrue()
        assertThat(declinedItem.get("restored").asBoolean()).isFalse()

        val pendingItem = items.single { it.get("topup_id").asString() == pendingTopup }
        assertThat(pendingItem.get("type").asString()).isEqualTo("TOPUP")
        assertThat(pendingItem.get("method").asString()).isEqualTo("GOOGLE_PAY")
        assertThat(pendingItem.get("status").asString()).isEqualTo("PROCESSING")
        assertThat(pendingItem.get("amount_minor").asLong()).isEqualTo(1_000)
        assertThat(pendingItem.get("balance_after_minor").isNull).isTrue()
        assertThat(pendingItem.get("restored").asBoolean()).isFalse()
        assertBalanceInvariant()
    }

    private fun createTopup(customerId: String, amountMinor: Long, method: String): String {
        val response = shop.createTopup(customerId, "key-${UUID.randomUUID()}", amountMinor, method)
        assertThat(response.status).isEqualTo(201)
        return response.json().get("id").asString()
    }
}
