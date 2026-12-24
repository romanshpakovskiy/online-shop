package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import com.example.shop.it.support.signWebhook
import com.example.shop.it.support.textOrNull
import com.example.shop.it.support.webhookBody
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Приём вебхуков на настоящем HTTP-эндпоинте магазина: проверка подписи,
 * идемпотентность по event_id и независимость от порядка доставки
 * (AC-03, AC-07, ADR-0001).
 */
internal class WebhookEndpointIT : IntegrationTestBase() {

    @BeforeEach
    fun createCustomer() {
        insertCustomer("roman", "Роман", "Р")
    }

    @Test
    fun `AC-03 — вебхук с верной подписью зачисляет, неверная подпись отклоняется без записи`() {
        val topupId = createTopup(5000)
        val operationId = operatorOperationId(topupId)
        val body = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            eventId = UUID.randomUUID().toString(),
        )

        val wrongSecret = shop.sendWebhook(body, signWebhook("another-secret", body))
        assertThat(wrongSecret.status).isEqualTo(401)
        assertThat(wrongSecret.json().get("code").asString()).isEqualTo("INVALID_SIGNATURE")

        val tampered = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            eventId = UUID.randomUUID().toString(),
        )
        val tamperedResult = shop.sendWebhook(tampered, signWebhook(TEST_WEBHOOK_SECRET, body))
        assertThat(tamperedResult.status).isEqualTo(401)
        assertThat(tamperedResult.json().get("code").asString()).isEqualTo("INVALID_SIGNATURE")

        val missingSignature = shop.sendWebhook(body, signature = null)
        assertThat(missingSignature.status).isEqualTo(401)
        assertThat(missingSignature.json().get("code").asString()).isEqualTo("INVALID_SIGNATURE")

        assertThat(shopCount("webhook_events")).isEqualTo(0)
        assertThat(topupDb(topupId)?.status).isEqualTo("PROCESSING")
        assertThat(balanceOf("roman")).isEqualTo(0)

        val accepted = shop.sendWebhook(body, signWebhook(TEST_WEBHOOK_SECRET, body))
        assertThat(accepted.status).isEqualTo(200)
        val topup = awaitUntil("вебхук зачислен воркером") {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        assertThat(topup.source).isEqualTo("WEBHOOK")
        assertThat(topup.reconciliationRunId).isNull()
        val event = shopJdbc.sql(
            "SELECT event_type, result, processed_at FROM webhook_events WHERE reference = :ref",
        )
            .param("ref", topupId)
            .query { rs, _ ->
                Triple(rs.getString("event_type"), rs.getString("result"), rs.getObject("processed_at"))
            }
            .single()
        assertThat(event.first).isEqualTo("payment.confirmed")
        assertThat(event.second).isEqualTo("OK")
        assertThat(event.third).isNotNull()
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-07 — подписанные события не по порядку и повторно не меняют зачисленный баланс`() {
        val topupId = createTopup(5000)
        val operationId = operatorOperationId(topupId)
        val now = Instant.now()
        val failedFirst = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            eventId = UUID.randomUUID().toString(),
            type = "payment.failed",
            occurredAt = now,
        )
        assertThat(shop.sendWebhook(failedFirst, signWebhook(TEST_WEBHOOK_SECRET, failedFirst)).status)
            .isEqualTo(200)
        val failed = awaitUntil("отказ оператора перевёл пополнение в FAILED") {
            topupDb(topupId)?.takeIf { it.status == "FAILED" }
        }
        assertThat(failed.failureReason).isEqualTo("DECLINED")
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertThat(shopCount("ledger_entries")).isEqualTo(0)

        // Поздний успех с более ранним occurred_at: порядок доставки не важен.
        val confirmedLate = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            eventId = UUID.randomUUID().toString(),
            type = "payment.confirmed",
            occurredAt = now.minusSeconds(60),
        )
        assertThat(shop.sendWebhook(confirmedLate, signWebhook(TEST_WEBHOOK_SECRET, confirmedLate)).status)
            .isEqualTo(200)
        val credited = awaitUntil("поздний успех зачислил пополнение") {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        assertThat(credited.source).isEqualTo("WEBHOOK")
        assertThat(credited.failureReason).isNull()
        assertThat(credited.failedAt).isNull()
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        assertThat(awaitProcessedEvents(2)).hasSize(2)

        val repeatedSameEvent = shop.sendWebhook(confirmedLate, signWebhook(TEST_WEBHOOK_SECRET, confirmedLate))
        assertThat(repeatedSameEvent.status).isEqualTo(200)
        assertThat(shopCount("webhook_events")).isEqualTo(2)

        val failedAgain = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            eventId = UUID.randomUUID().toString(),
            type = "payment.failed",
            occurredAt = now.plusSeconds(30),
        )
        val confirmedAgain = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            eventId = UUID.randomUUID().toString(),
            type = "payment.confirmed",
            occurredAt = now.plusSeconds(1),
        )
        assertThat(shop.sendWebhook(failedAgain, signWebhook(TEST_WEBHOOK_SECRET, failedAgain)).status)
            .isEqualTo(200)
        assertThat(shop.sendWebhook(confirmedAgain, signWebhook(TEST_WEBHOOK_SECRET, confirmedAgain)).status)
            .isEqualTo(200)
        val processed = awaitProcessedEvents(4)
        assertThat(processed).allSatisfy { (_, result) -> assertThat(result).isEqualTo("OK") }

        val afterRepeats = requireNotNull(topupDb(topupId))
        assertThat(afterRepeats.status).isEqualTo("CREDITED")
        assertThat(afterRepeats.source).isEqualTo("WEBHOOK")
        assertThat(afterRepeats.creditedAt).isEqualTo(credited.creditedAt)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        assertBalanceInvariant()
    }

    private fun createTopup(amountMinor: Long): String {
        val response = shop.createTopup("roman", "key-${UUID.randomUUID()}", amountMinor, method = "CARD")
        assertThat(response.status).isEqualTo(201)
        return response.json().get("id").asString()
    }

    private fun operatorOperationId(topupId: String): String {
        val response = operator.operationByReference(topupId)
        assertThat(response.status).isEqualTo(200)
        return requireNotNull(response.json().textOrNull("operation_id")) {
            "операция по ссылке $topupId не найдена"
        }
    }

    private fun awaitProcessedEvents(expected: Int): List<Pair<String, String>> = awaitUntil(
        "обработано $expected событий вебхуков",
    ) {
        shopJdbc.sql(
            "SELECT operator_event_id, result FROM webhook_events WHERE processed_at IS NOT NULL",
        )
            .query { rs, _ -> rs.getString("operator_event_id") to rs.getString("result") }
            .list()
            .takeIf { it.size == expected }
    }
}
