package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.WebhookStubServer
import com.example.operatormock.support.awaitUntil
import com.example.operatormock.support.flag
import com.example.operatormock.support.items
import com.example.operatormock.support.number
import com.example.operatormock.support.text
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.http.HttpStatus
import tools.jackson.databind.json.JsonMapper

/** Административные эндпоинты T-06: частичные режимы сбоев, отказ, очередь, FLUSH. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminEndpointsTest {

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
        val response = app.api.putFaults(
            mapOf(
                "confirm_delay_ms" to null,
                "webhook_delay_ms" to null,
                "webhook_drop" to false,
                "webhook_duplicate" to false,
                "hold_delivery" to false,
            ),
        )
        assertEquals(HttpStatus.OK, response.statusCode)
    }

    @AfterEach
    fun assertInvariants() {
        TestDb.assertDeliveryInvariants()
    }

    @Test
    fun `режимы сбоев читаются, меняются частично и отклоняют неверный ввод`() {
        val initial = app.api.getFaults()
        assertEquals(HttpStatus.OK, initial.statusCode)
        assertEquals(
            setOf(
                "confirm_delay_ms", "webhook_delay_ms", "webhook_drop",
                "webhook_duplicate", "hold_delivery",
            ),
            initial.body?.keys,
        )
        assertNull(initial.body?.get("confirm_delay_ms"))
        assertEquals(false, initial.body?.flag("webhook_drop"))

        val partial = app.api.putFaults(mapOf("webhook_drop" to true))
        assertEquals(HttpStatus.OK, partial.statusCode)
        assertEquals(true, partial.body?.flag("webhook_drop"))
        assertEquals(false, partial.body?.flag("hold_delivery"))

        val second = app.api.putFaults(mapOf("confirm_delay_ms" to 250))
        assertEquals(HttpStatus.OK, second.statusCode)
        assertEquals(250, second.body?.number("confirm_delay_ms"))
        assertEquals(true, second.body?.flag("webhook_drop"), "частичное обновление не сбрасывает другие поля")

        val resetDelay = app.api.putFaults(mapOf("confirm_delay_ms" to null))
        assertEquals(HttpStatus.OK, resetDelay.statusCode)
        assertNull(resetDelay.body?.get("confirm_delay_ms"))
        assertEquals(true, resetDelay.body?.flag("webhook_drop"))

        val unknown = app.api.putFaults(mapOf("unknown_field" to 1))
        assertEquals(HttpStatus.BAD_REQUEST, unknown.statusCode)
        assertEquals("INVALID_REQUEST", unknown.body?.text("code"))

        val negative = app.api.putFaults(mapOf("webhook_delay_ms" to -1))
        assertEquals(HttpStatus.BAD_REQUEST, negative.statusCode)
        assertEquals("INVALID_REQUEST", negative.body?.text("code"))

        val wrongType = app.api.putFaults(mapOf("webhook_drop" to "yes"))
        assertEquals(HttpStatus.BAD_REQUEST, wrongType.statusCode)
        assertEquals("INVALID_REQUEST", wrongType.body?.text("code"))

        val notObject = app.api.putFaultsRaw(listOf("webhook_drop"))
        assertEquals(HttpStatus.BAD_REQUEST, notObject.statusCode)
        assertEquals("INVALID_REQUEST", notObject.body?.text("code"))
    }

    @Test
    fun `отказ администратором завершает платёж и доставляет payment_failed`() {
        app.api.putFaults(mapOf("confirm_delay_ms" to 60_000))
        val reference = "admin-fail-${UUID.randomUUID()}"
        app.api.register(reference)
        val confirmed = app.api.confirm(reference)
        assertEquals("AUTHORIZED", confirmed.body?.text("status"))

        val unknown = app.api.failPayment("no-such-${UUID.randomUUID()}")
        assertEquals(HttpStatus.NOT_FOUND, unknown.statusCode)
        assertEquals("OPERATION_NOT_FOUND", unknown.body?.text("code"))

        val pending = "admin-pending-${UUID.randomUUID()}"
        app.api.register(pending)
        val notCompleted = app.api.redeliver(pending)
        assertEquals(HttpStatus.CONFLICT, notCompleted.statusCode)
        assertEquals("PAYMENT_NOT_COMPLETED", notCompleted.body?.text("code"))

        val failed = app.api.failPayment(reference)
        assertEquals(HttpStatus.OK, failed.statusCode)
        assertEquals("FAILED", failed.body?.text("status"))

        val captured = awaitUntil("payment.failed доставлен в магазин") {
            stub.requests.firstOrNull { it.body.contains(reference) }
        }
        val payload = JSON_MAPPER.readTree(captured.body)
        assertEquals("payment.failed", payload.get("type").asString())
        assertEquals(reference, payload.get("reference").asString())

        awaitUntil("доставка отказа доведена до DELIVERED") {
            TestDb.deliveryStatus(reference)?.takeIf { it == "DELIVERED" }
        }

        val again = app.api.failPayment(reference)
        assertEquals(HttpStatus.OK, again.statusCode, "повторный отказ идемпотентен")
        assertEquals("FAILED", again.body?.text("status"))
        assertEquals(1, stub.requests.count { it.body.contains(reference) }, "второе событие не создаётся")
    }

    @Test
    fun `очередь доставок фильтруется по статусу и отдаётся страницами`() {
        app.api.putFaults(mapOf("hold_delivery" to true))
        val references = (1..3).map { "admin-queue-$it-${UUID.randomUUID()}" }
        references.forEach { reference ->
            app.api.register(reference)
            app.api.confirm(reference)
        }
        awaitUntil("три доставки в очереди") {
            val queued = app.api.deliveries(status = "QUEUED").body?.items().orEmpty()
            queued.takeIf { it.size == 3 }
        }

        val firstPage = app.api.deliveries(status = "QUEUED", limit = 2)
        assertEquals(HttpStatus.OK, firstPage.statusCode)
        assertEquals(2, firstPage.body?.items()?.size)
        val nextOffset = (firstPage.body?.get("next_offset") as? Number)?.toInt()
        assertEquals(2, nextOffset)

        val secondPage = app.api.deliveries(status = "QUEUED", limit = 2, offset = 2)
        assertEquals(1, secondPage.body?.items()?.size)
        assertNull(secondPage.body?.get("next_offset"))

        val dropped = app.api.deliveries(status = "DROPPED")
        assertEquals(HttpStatus.OK, dropped.statusCode)
        assertTrue(dropped.body?.items().orEmpty().isEmpty())

        val invalid = app.api.deliveries(status = "BOGUS")
        assertEquals(HttpStatus.BAD_REQUEST, invalid.statusCode)
        assertEquals("INVALID_REQUEST", invalid.body?.text("code"))

        val flush = app.api.flush()
        assertEquals(HttpStatus.OK, flush.statusCode)
        awaitUntil("доставки очереди выпущены и доставлены") {
            references.all { reference ->
                val rows = app.api.deliveries().body?.items().orEmpty()
                    .filter { it.text("reference") == reference }
                rows.isNotEmpty() && rows.all { it.text("status") == "DELIVERED" }
            }.takeIf { it }
        }
    }

    private companion object {
        val JSON_MAPPER = JsonMapper.builder().build()
    }
}
