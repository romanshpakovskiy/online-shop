package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import com.example.shop.it.support.signWebhook
import com.example.shop.it.support.webhookBody
import java.time.Duration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * NFR-02: событие принято в inbox, но ещё не обработано; магазин перезапускается
 * на той же базе — воркер нового контекста доводит обработку без потери и без
 * двойного зачисления, поздний повтор не меняет баланс.
 */
internal class RestartIT : IntegrationTestBase() {

    @BeforeEach
    fun createCustomer() {
        insertCustomer("roman", "Роман", "Р")
    }

    /** Первый контекст не разбирает очередь: событие должно пережить перезапуск. */
    override fun initialShopConfig(): Map<String, String> =
        mapOf("webhook.worker.poll-interval" to "1h")

    @Test
    fun `NFR-02 — перезапуск между приёмом и обработкой завершает обработку без двойного зачисления`() {
        val created = shop.createTopup("roman", "restart-key-${System.nanoTime()}", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()
        val operationId = operator.operationByReference(topupId).json().get("operation_id").asString()

        val body = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            method = "CARD",
        )
        val signature = signWebhook(TEST_WEBHOOK_SECRET, body)
        assertThat(shop.sendWebhook(body, signature).status).isEqualTo(200)
        awaitUntil("вебхук принят в inbox и ждёт обработки") {
            shopJdbc.sql(
                "SELECT COUNT(*) FROM webhook_events WHERE reference = :ref AND processed_at IS NULL",
            )
                .param("ref", topupId)
                .query(Long::class.java)
                .single()
                .takeIf { it == 1L }
        }
        assertThat(balanceOf("roman")).isEqualTo(0)

        val restartStarted = System.nanoTime()
        restartShop()
        val credited = awaitUntil(
            "новый контекст обработал принятый вебхук",
            timeout = Duration.ofSeconds(10),
        ) {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        val restartAndProcessMs = Duration.ofNanos(System.nanoTime() - restartStarted).toMillis()
        println("NFR-02 timings: restart and process inbox=${restartAndProcessMs}ms")

        assertThat(credited.source).isEqualTo("WEBHOOK")
        assertThat(credited.reconciliationRunId).isNull()
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)

        // Повтор того же события (тот же event_id) и новое событие по уже зачисленному
        // пополнению не меняют баланс и леджер.
        assertThat(shop.sendWebhook(body, signature).status).isEqualTo(200)
        val repeatedBody = webhookBody(
            reference = topupId,
            amountMinor = 5000,
            operationId = operationId,
            method = "CARD",
        )
        assertThat(
            shop.sendWebhook(
                repeatedBody,
                signWebhook(TEST_WEBHOOK_SECRET, repeatedBody),
            ).status,
        ).isEqualTo(200)
        awaitUntil("повторные события обработаны без второго зачисления") {
            val processed = shopJdbc.sql(
                "SELECT COUNT(*) FROM webhook_events WHERE reference = :ref AND processed_at IS NOT NULL",
            )
                .param("ref", topupId)
                .query(Long::class.java)
                .single()
            processed.takeIf { it == 2L }
        }
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        assertThat(topupDb(topupId)?.source).isEqualTo("WEBHOOK")
        assertBalanceInvariant()
    }
}
