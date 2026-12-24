package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.WebhookStubServer
import com.example.operatormock.support.awaitUntil
import com.example.operatormock.support.moment
import com.example.operatormock.support.number
import com.example.operatormock.support.text
import java.time.Instant
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * Диспетчер доставляет вебхуки на локальный stub-сервер: контракт тела,
 * подпись HMAC-SHA256 и итоговый статус DELIVERED (architecture.md, §7).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebhookDeliveryTest {

    private lateinit var stub: WebhookStubServer
    private lateinit var app: MockApp

    @BeforeAll
    fun start() {
        SharedPostgres.reset()
        stub = WebhookStubServer()
        app = MockApp.start(
            "operator.webhook.url" to stub.url,
            "operator.webhook.secret" to SECRET,
            "operator.payments.confirm-delay" to "100ms",
            "operator.scanner.interval" to "25ms",
            "operator.dispatcher.poll-interval" to "25ms",
            "operator.dispatcher.backoff-initial" to "100ms",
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
    }

    @Test
    fun `диспетчер доставляет вебхук с подписью и телом контракта и доводит до DELIVERED`() {
        val reference = "hook-${UUID.randomUUID()}"
        app.api.register(reference, amountMinor = 7777, method = "CARD")
        app.api.confirm(reference)

        val operationId = app.api.byReference(reference).body!!.text("operation_id")
        val captured = awaitUntil("вебхук по $reference доставлен на stub") {
            stub.requests.firstOrNull { it.body.contains(reference) }
        }

        assertEquals("/webhooks", captured.path, "доставка идёт по адресу SHOP_WEBHOOK_URL")

        // Тело — контракт architecture.md, §7, ровно семь полей.
        val payload = TestDb.query(
            "SELECT payload FROM deliveries WHERE reference = ?",
            listOf(reference),
        ) { it.getString(1) }.single()
        val node = JSON_MAPPER.readTree(payload)
        assertEquals(
            setOf("event_id", "type", "operation_id", "reference", "amount_minor", "method", "occurred_at"),
            node.properties().asSequence().map { it.key }.toSet(),
            "тело вебхука — ровно поля контракта",
        )
        assertEquals("payment.confirmed", node.get("type").asString())
        assertEquals(reference, node.get("reference").asString())
        assertEquals(7777, node.get("amount_minor").asLong())
        assertEquals("CARD", node.get("method").asString())
        assertEquals(operationId, node.get("operation_id").asString())
        assertNotNull(node.get("event_id").asString())
        assertNotNull(Instant.parse(node.get("occurred_at").asString()), "occurred_at — момент ISO-8601")
        assertEquals(
            node.get("event_id").asString(),
            JSON_MAPPER.readTree(captured.body).get("event_id").asString(),
            "доставленное тело совпадает с сохранённым payload",
        )

        // Строка доставки доведена до DELIVERED с одной попыткой.
        awaitUntil("строка доставки в статусе DELIVERED") {
            TestDb.deliveryStatus(reference)?.takeIf { it == "DELIVERED" }
        }
        assertEquals(1, TestDb.deliveryAttempts(reference))
        TestDb.assertDeliveryInvariants()
    }

    @Test
    fun `подпись — заголовок сходится с HMAC, посчитанным тем же секретом по t и телу`() {
        val reference = "sign-${UUID.randomUUID()}"
        app.api.register(reference, amountMinor = 500)
        app.api.confirm(reference)

        val captured = awaitUntil("подписанный вебхук по $reference получен") {
            stub.requests.firstOrNull { it.body.contains(reference) }
        }
        val signature = captured.headers["x-operator-signature"]
        assertNotNull(signature, "заголовок X-Operator-Signature присутствует")

        val match = SIGNATURE_FORMAT.find(signature)
        assertNotNull(match, "заголовок вида t=<unix-сек>, v1=<hex>: $signature")
        val seconds = match.groupValues[1]
        val v1 = match.groupValues[2]

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(SECRET.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val message = "$seconds.${captured.body}".toByteArray(Charsets.UTF_8)
        val expected = mac.doFinal(message).joinToString(separator = "") { "%02x".format(it) }
        assertEquals(expected, v1, "v1 = hex(HMAC-SHA256(секрет, t + \".\" + тело))")
        assertTrue(seconds.toLong() > 0, "t — unix-секунды")

        TestDb.assertDeliveryInvariants()
    }

    private companion object {
        const val SECRET = "test-secret-01"
        val SIGNATURE_FORMAT = Regex("^t=(\\d+), v1=([0-9a-f]+)$")
        val JSON_MAPPER = tools.jackson.databind.json.JsonMapper.builder().build()
    }
}
