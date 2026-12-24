package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import java.time.Duration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * NFR-05: по метрикам /actuator/prometheus видно отставание очереди вебхуков
 * (размер и возраст старейшего сообщения), цикл сверки и отклонённую оплату.
 */
internal class MetricsIT : IntegrationTestBase() {

    /** Воркер не разбирает очередь: проверяем gauge ожидающей очереди. */
    override fun initialShopConfig(): Map<String, String> =
        mapOf("webhook.worker.poll-interval" to "1h")

    @Test
    fun `NFR-05 — метрики очереди, сверки и отказов отражают сценарий`() {
        fundCustomer("roman", 3000)

        // Одно старое ожидающее событие в inbox (воркер отключён на 1 час).
        shopJdbc.sql(
            """
            INSERT INTO webhook_events (operator_event_id, event_type, operation_id, reference,
                                        body, status, attempts, next_attempt_at, received_at)
            VALUES ('metrics-pending-event', 'payment.confirmed', 'op-metrics', '999999',
                    '{}', 'QUEUED', 0, now() + INTERVAL '1 hour', now() - INTERVAL '10 seconds')
            """.trimIndent(),
        ).update()

        // Отказ оплаты из-за нехватки средств — счётчик payments_declined_total.
        val orderId = insertOrder("roman", 5000)
        val declined = shop.payOrder("roman", orderId.toString(), "metrics-declined-key")
        assertThat(declined.status).isEqualTo(409)
        assertThat(declined.json().get("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")

        // Ручная сверка зачисляет пополнение — метрики циклов и восстановленных.
        // Вебхук мока теряется, чтобы не добавлять второе событие в ожидающую очередь.
        operator.setWebhookDrop(true)
        val created = shop.createTopup("roman", "metrics-topup-key", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()
        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)
        awaitUntil("операция доведена до SUCCESS") {
            operator.operationByReference(topupId)
                .json()
                .get("status")
                .asString()
                .takeIf { it == "SUCCESS" }
        }
        val refreshed = shop.refreshTopup("roman", topupId)
        assertThat(refreshed.status).isEqualTo(200)
        assertThat(refreshed.json().get("status").asString()).isEqualTo("CREDITED")
        assertThat(refreshed.json().get("source").asString()).isEqualTo("RECONCILIATION")

        val scrape = shop.prometheus()
        assertThat(scrape.status).isEqualTo(200)
        val prometheus = scrape.body

        val pending = metricValue(prometheus, "webhook_inbox_pending")
        val oldestAge = metricValue(prometheus, "webhook_inbox_oldest_age_seconds")
        val reconciliationRuns = metricValue(prometheus, "reconciliation_runs_total", """result="done"""")
        val reconciliationCredited = metricValue(prometheus, "reconciliation_credited_total")
        val declinedTotal = metricValue(prometheus, "payments_declined_total")

        assertThat(pending).isEqualTo(1.0)
        assertThat(oldestAge).isBetween(9.0, 120.0)
        assertThat(reconciliationRuns).isGreaterThanOrEqualTo(1.0)
        assertThat(reconciliationCredited).isGreaterThanOrEqualTo(1.0)
        assertThat(declinedTotal).isEqualTo(1.0)
        assertBalanceInvariant()
    }

    private fun metricValue(prometheus: String, name: String, tag: String? = null): Double {
        val line = prometheus.lineSequence().firstOrNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                false
            } else if (tag == null) {
                trimmed.startsWith("$name ")
            } else {
                trimmed.startsWith("$name{") && trimmed.contains(tag)
            }
        } ?: error("Метрика $name${tag?.let { "{$it}" }.orEmpty()} не найдена в /actuator/prometheus")
        return line.trim().substringAfterLast(' ').toDouble()
    }
}
