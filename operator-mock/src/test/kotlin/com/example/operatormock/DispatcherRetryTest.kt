package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.WebhookStubServer
import com.example.operatormock.support.awaitUntil
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * При отказе магазина диспетчер повторяет доставку с нарастающей паузой
 * и при маленьком пределе попыток доводит строку до EXHAUSTED и метрику
 * deliveries_exhausted_total (architecture.md, §9).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DispatcherRetryTest {

    private lateinit var stub: WebhookStubServer
    private lateinit var app: MockApp

    @BeforeAll
    fun start() {
        SharedPostgres.reset()
        stub = WebhookStubServer()
        app = MockApp.start(
            "operator.webhook.url" to stub.url,
            "operator.payments.confirm-delay" to "50ms",
            "operator.scanner.interval" to "20ms",
            "operator.dispatcher.poll-interval" to "20ms",
            "operator.dispatcher.max-attempts" to "2",
            "operator.dispatcher.backoff-initial" to "150ms",
            "operator.dispatcher.backoff-max" to "300ms",
            "operator.dispatcher.claim-lease" to "2s",
        )
    }

    @AfterAll
    fun stop() {
        app.close()
        stub.close()
    }

    @BeforeEach
    fun resetScenario() {
        SharedPostgres.reset()
        stub.reset()
        stub.responseStatus = 500
    }

    @Test
    fun `при отказе магазина диспетчер повторяет с паузой и доводит до EXHAUSTED`() {
        val reference = "retry-${UUID.randomUUID()}"
        app.api.register(reference)
        app.api.confirm(reference)

        awaitUntil("строка доставки доведена до EXHAUSTED") {
            TestDb.deliveryStatus(reference)?.takeIf { it == "EXHAUSTED" }
        }

        assertEquals(2, stub.requests.size, "ровно max-attempts попыток: первая и один повтор")
        assertEquals(2, TestDb.deliveryAttempts(reference))

        // Нарастающая пауза: между попытками не меньше backoff-initial.
        val attempts = stub.requests
        val gap = Duration.between(attempts[0].receivedAt, attempts[1].receivedAt)
        assertTrue(gap.toMillis() >= 150, "повтор идёт не раньше паузы: $gap")
        assertTrue(gap.toMillis() <= 5_000, "повтор не откладывается надолго: $gap")

        // Метрика-счётчик исчерпанных доставок отражает сценарий.
        val prometheus = app.api.prometheus()
        assertTrue(prometheus.contains("deliveries_exhausted_total"), "метрика deliveries_exhausted_total присутствует")
        val value = prometheus
            .lineSequence()
            .firstOrNull { it.startsWith("deliveries_exhausted_total") && !it.startsWith("#") }
            ?.substringAfterLast(" ")
            ?.toDoubleOrNull()
        assertEquals(1.0, value, "одна исчерпанная доставка в счётчике")

        TestDb.assertDeliveryInvariants()
    }
}
