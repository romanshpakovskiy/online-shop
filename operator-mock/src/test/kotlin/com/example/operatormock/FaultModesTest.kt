package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.WebhookStubServer
import com.example.operatormock.support.awaitFor
import com.example.operatormock.support.awaitUntil
import com.example.operatormock.support.flag
import com.example.operatormock.support.items
import com.example.operatormock.support.moment
import com.example.operatormock.support.number
import com.example.operatormock.support.text
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.http.HttpStatus
import tools.jackson.databind.json.JsonMapper

/**
 * NFR-06: каждый режим сбоев, включённый через PUT /admin/faults, меняет
 * поведение доставки и жизненного цикла (architecture.md, §9; ADR-0005).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FaultModesTest {

    private lateinit var stub: WebhookStubServer
    private lateinit var app: MockApp

    @BeforeAll
    fun start() {
        SharedPostgres.reset()
        stub = WebhookStubServer()
        app = MockApp.start(
            "operator.webhook.url" to stub.url,
            "operator.payments.confirm-delay" to "150ms",
            "operator.scanner.interval" to "25ms",
            "operator.dispatcher.poll-interval" to "20ms",
            "operator.dispatcher.backoff-initial" to "100ms",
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
        resetFaults()
    }

    @AfterEach
    fun assertInvariants() {
        TestDb.assertDeliveryInvariants()
    }

    @Test
    fun `NFR-06 — каждый режим меняет поведение доставки — confirm_delay_ms`() {
        val update = app.api.putFaults(mapOf("confirm_delay_ms" to 800))
        assertEquals(HttpStatus.OK, update.statusCode)
        assertEquals(800, update.body?.number("confirm_delay_ms"))

        val reference = uniqueReference("confirm-delay")
        app.api.register(reference)
        val confirmed = app.api.confirm(reference)
        assertEquals("AUTHORIZED", confirmed.body?.text("status"))
        val authorizedAt = confirmed.body!!.moment("authorized_at")

        val completed = awaitUntil("платёж доведён до SUCCESS с задержкой") {
            app.api.byReference(reference).body?.takeIf { it.text("status") == "SUCCESS" }
        }
        val waiting = Duration.between(authorizedAt, completed.moment("completed_at"))
        assertTrue(waiting.toMillis() >= 650, "confirm_delay_ms=800 задерживает успех: $waiting")
        awaitUntil("вебхук доставлен") {
            TestDb.deliveryStatus(reference)?.takeIf { it == "DELIVERED" }
        }
    }

    @Test
    fun `NFR-06 — каждый режим меняет поведение доставки — webhook_delay_ms`() {
        app.api.putFaults(mapOf("webhook_delay_ms" to 800, "hold_delivery" to true))

        val references = (1..8).map { uniqueReference("webhook-delay-$it") }
        references.forEach { reference ->
            app.api.register(reference)
            app.api.confirm(reference)
        }

        val items = awaitUntil("все доставки накоплены в QUEUED") {
            val queued = app.api.deliveries(status = "QUEUED").body?.items().orEmpty()
            queued.takeIf { it.size == references.size }
        }
        val delays = items.map {
            Duration.between(it.moment("created_at"), it.moment("next_attempt_at")).toMillis()
        }
        assertTrue(delays.all { it in 0..800 }, "задержка не больше webhook_delay_ms: $delays")
        assertTrue(delays.max() > 150, "часть вебхуков реально отложена: $delays")

        val flush = app.api.flush()
        assertEquals(HttpStatus.OK, flush.statusCode)
        awaitUntil("после FLUSH доставлены все вебхуки") {
            val queued = app.api.deliveries(status = "QUEUED").body?.items().orEmpty()
            (queued.isEmpty() && references.all { delivered(it) }).takeIf { it }
        }
        assertEquals(8, stub.requests.count { request -> references.any { request.body.contains(it) } })
    }

    @Test
    fun `NFR-06 — каждый режим меняет поведение доставки — webhook_drop`() {
        app.api.putFaults(mapOf("webhook_drop" to true))

        val reference = uniqueReference("webhook-drop")
        app.api.register(reference)
        app.api.confirm(reference)
        awaitUntil("платёж доведён до SUCCESS") {
            app.api.byReference(reference).body?.takeIf { it.text("status") == "SUCCESS" }
        }

        val dropped = awaitUntil("потерянная доставка видна со статусом DROPPED") {
            app.api.deliveries(status = "DROPPED").body?.items()
                ?.singleOrNull { it.text("reference") == reference }
        }
        assertEquals("DROPPED", dropped.text("status"))
        awaitFor(Duration.ofMillis(200))
        assertTrue(stub.requests.none { it.body.contains(reference) }, "потерянный вебхук не доставляется")
        assertEquals(0, TestDb.deliveryAttempts(reference), "повтора у потерянного вебхука нет")

        app.api.putFaults(mapOf("webhook_drop" to false))
        val redelivery = app.api.redeliver(reference)
        assertEquals(HttpStatus.OK, redelivery.statusCode)
        assertNotEquals(dropped.text("event_id"), redelivery.body?.text("event_id"), "новый event_id")

        val captured = awaitUntil("повторное событие доставлено") {
            stub.requests.firstOrNull { it.body.contains(reference) }
        }
        val payloadEventId = JSON_MAPPER.readTree(captured.body).get("event_id").asString()
        assertEquals(redelivery.body?.text("event_id"), payloadEventId)

        val rows = awaitUntil("повторная доставка доведена до DELIVERED") {
            val matching = app.api.deliveries().body?.items().orEmpty()
                .filter { it.text("reference") == reference }
            matching.takeIf { list -> list.any { it.text("status") == "DELIVERED" } }
        }
        assertEquals(2, rows.size, "потерянное событие и повтор с новым event_id")
        assertEquals(1, rows.count { it.text("status") == "DROPPED" })
    }

    @Test
    fun `NFR-06 — каждый режим меняет поведение доставки — webhook_duplicate`() {
        app.api.putFaults(mapOf("webhook_duplicate" to true))

        val reference = uniqueReference("webhook-duplicate")
        app.api.register(reference)
        app.api.confirm(reference)

        val captured = awaitUntil("вебхук доставлен дважды") {
            val matching = stub.requests.filter { it.body.contains(reference) }
            matching.takeIf { it.size == 2 }
        }
        val eventIds = captured.map { JSON_MAPPER.readTree(it.body).get("event_id").asString() }
        assertEquals(1, eventIds.toSet().size, "дублируется то же событие с тем же event_id")

        awaitUntil("доставка доведена до DELIVERED") {
            TestDb.deliveryStatus(reference)?.takeIf { it == "DELIVERED" }
        }
        val rows = app.api.deliveries().body?.items().orEmpty()
            .filter { it.text("reference") == reference }
        assertEquals(1, rows.size, "дубль не создаёт второе событие в очереди")
        assertEquals(1, TestDb.deliveryAttempts(reference))
    }

    @Test
    fun `NFR-06 — каждый режим меняет поведение доставки — hold_delivery`() {
        app.api.putFaults(mapOf("hold_delivery" to true))

        val references = (1..2).map { uniqueReference("hold-$it") }
        references.forEach { reference ->
            app.api.register(reference)
            app.api.confirm(reference)
        }
        awaitUntil("доставки накоплены в QUEUED") {
            val queued = app.api.deliveries(status = "QUEUED").body?.items().orEmpty()
            queued.takeIf { it.size == references.size }
        }

        awaitFor(Duration.ofMillis(300))
        assertTrue(stub.requests.none { request -> references.any { request.body.contains(it) } })
        assertEquals(2, app.api.deliveries(status = "QUEUED").body!!.items().size)

        val flush = app.api.flush()
        assertEquals(HttpStatus.OK, flush.statusCode)
        assertEquals(false, flush.body?.flag("hold_delivery"))
        assertEquals(false, app.api.getFaults().body?.flag("hold_delivery"))

        awaitUntil("после FLUSH обе доставки доставлены") {
            (stub.requests.count { request -> references.any { request.body.contains(it) } } == 2)
                .takeIf { it }
        }
        awaitUntil("доставки доведены до DELIVERED") {
            references.all { delivered(it) }.takeIf { it }
        }
    }

    private fun delivered(reference: String): Boolean {
        val matching = app.api.deliveries().body?.items().orEmpty()
            .filter { it.text("reference") == reference }
        return matching.isNotEmpty() && matching.all { it.text("status") == "DELIVERED" }
    }

    private fun resetFaults() {
        val response = app.api.putFaults(
            mapOf(
                "confirm_delay_ms" to null,
                "webhook_delay_ms" to null,
                "webhook_drop" to false,
                "webhook_duplicate" to false,
                "hold_delivery" to false,
            ),
        )
        assertEquals(HttpStatus.OK, response.statusCode, "сброс режимов сбоев перед сценарием")
    }

    private fun uniqueReference(prefix: String) = "$prefix-${UUID.randomUUID()}"

    private companion object {
        val JSON_MAPPER = JsonMapper.builder().build()
    }
}
