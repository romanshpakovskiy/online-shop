package com.example.shop.webhook

import com.example.shop.support.IntegrationTestBase
import com.example.shop.support.OperatorStubServer
import com.example.shop.support.awaitUntil
import com.example.shop.support.signWebhook
import com.example.shop.support.webhookBody
import java.time.Duration
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/**
 * Приём и обработка вебхуков: подпись, inbox с дедупом по `event_id`, воркер,
 * зачисление через `TopupCreditor`, отказ и поздний успех (AC-03, AC-04, AC-07, NFR-02).
 */
internal class WebhookFlowTest : IntegrationTestBase() {

    private val stub: OperatorStubServer get() = OperatorStubServer.shared
    private val secret: String get() = OperatorStubServer.TEST_WEBHOOK_SECRET

    @BeforeEach
    fun createCustomer() {
        insertCustomer(id = "roman", name = "Роман", initials = "Р")
    }

    @Test
    fun `AC-03 — вебхук зачисляет с источником «вебхук», сверка не участвует`() {
        val topupId = createTopup(amountMinor = 5000, method = "CARD")
        val body = webhookBody(
            type = "payment.confirmed",
            operationId = stub.operationIdFor(topupId) ?: UUID.randomUUID().toString(),
            reference = topupId,
            amountMinor = 5000,
            method = "CARD",
        )

        val response = sendWebhook(body)
        assertThat(response.response.status).isEqualTo(200)

        awaitTopupStatus(topupId, "CREDITED")
        val row = jdbc.sql(
            """
            SELECT status, source, credited_at, reconciliation_run_id, failure_reason, paid_at
              FROM topups WHERE id = :id
            """.trimIndent(),
        )
            .param("id", topupId.toLong())
            .query { rs, _ ->
                TopupState(
                    status = rs.getString("status"),
                    source = rs.getString("source"),
                    creditedAt = rs.getObject("credited_at"),
                    reconciliationRunId = rs.getObject("reconciliation_run_id"),
                    failureReason = rs.getString("failure_reason"),
                    paidAt = rs.getObject("paid_at"),
                )
            }
            .single()
        assertThat(row.status).isEqualTo("CREDITED")
        assertThat(row.source).isEqualTo("WEBHOOK")
        assertThat(row.creditedAt).isNotNull()
        assertThat(row.reconciliationRunId).isNull()
        assertThat(row.failureReason).isNull()
        assertThat(row.paidAt).isNull()

        assertThat(balanceOf("roman")).isEqualTo(5000)
        val ledger = jdbc.sql(
            "SELECT entry_type, amount_minor, balance_after_minor FROM ledger_entries WHERE topup_id = :id",
        )
            .param("id", topupId.toLong())
            .query { rs, _ ->
                Triple(rs.getString("entry_type"), rs.getLong("amount_minor"), rs.getLong("balance_after_minor"))
            }
            .list()
        assertThat(ledger).containsExactly(Triple("TOPUP", 5000L, 5000L))
        assertThat(count("reconciliation_runs")).isEqualTo(0)

        val event = inboxEvent(topupId)
        assertThat(event.status).isEqualTo("QUEUED")
        assertThat(event.result).isEqualTo("OK")
        assertThat(event.attempts).isEqualTo(0)
        assertThat(event.processedAt).isNotNull()
        assertBalanceInvariant()
    }

    @Test
    fun `AC-04 — отказ оператора ставит «Не прошло», баланс не меняется`() {
        val topupId = createTopup(amountMinor = 5000, method = "APPLE_PAY")
        val body = webhookBody(
            type = "payment.failed",
            operationId = stub.operationIdFor(topupId) ?: UUID.randomUUID().toString(),
            reference = topupId,
            amountMinor = 5000,
            method = "APPLE_PAY",
        )

        assertThat(sendWebhook(body).response.status).isEqualTo(200)
        awaitTopupStatus(topupId, "FAILED")

        val row = jdbc.sql(
            "SELECT status, failure_reason, failed_at, source, credited_at FROM topups WHERE id = :id",
        )
            .param("id", topupId.toLong())
            .query { rs, _ ->
                FailedState(
                    status = rs.getString("status"),
                    failureReason = rs.getString("failure_reason"),
                    failedAt = rs.getObject("failed_at"),
                    source = rs.getString("source"),
                    creditedAt = rs.getObject("credited_at"),
                )
            }
            .single()
        assertThat(row.status).isEqualTo("FAILED")
        assertThat(row.failureReason).isEqualTo("DECLINED")
        assertThat(row.failedAt).isNotNull()
        assertThat(row.source).isNull()
        assertThat(row.creditedAt).isNull()
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertThat(count("ledger_entries")).isEqualTo(0)
        val event = inboxEvent(topupId)
        assertThat(event.result).isEqualTo("OK")
        assertThat(event.processedAt).isNotNull()
        assertBalanceInvariant()
    }

    @Test
    fun `AC-07 — поздний успех после «Не прошло» зачисляется`() {
        val topupId = createTopup(amountMinor = 4000, method = "CARD")
        val failedBody = webhookBody(
            type = "payment.failed",
            operationId = stub.operationIdFor(topupId) ?: UUID.randomUUID().toString(),
            reference = topupId,
            amountMinor = 4000,
            method = "CARD",
        )
        assertThat(sendWebhook(failedBody).response.status).isEqualTo(200)
        awaitTopupStatus(topupId, "FAILED")

        val confirmedBody = webhookBody(
            type = "payment.confirmed",
            operationId = stub.operationIdFor(topupId) ?: UUID.randomUUID().toString(),
            reference = topupId,
            amountMinor = 4000,
            method = "CARD",
        )
        assertThat(sendWebhook(confirmedBody).response.status).isEqualTo(200)
        awaitTopupStatus(topupId, "CREDITED")
        val creditedAt = assertCreditedOnceAfterFailure(topupId)

        // Повтор того же event_id: вторая строка inbox не появляется, проводки нет.
        assertThat(sendWebhook(confirmedBody).response.status).isEqualTo(200)
        assertThat(inboxCount(topupId)).isEqualTo(2)

        // Новый event_id по той же операции: обработано без изменений баланса и источника.
        val repeatBody = webhookBody(
            type = "payment.confirmed",
            operationId = stub.operationIdFor(topupId) ?: UUID.randomUUID().toString(),
            reference = topupId,
            amountMinor = 4000,
            method = "CARD",
        )
        assertThat(sendWebhook(repeatBody).response.status).isEqualTo(200)
        awaitUntil("все три события вебхука обработаны") {
            val processed = jdbc.sql("SELECT COUNT(*) FROM webhook_events WHERE processed_at IS NOT NULL")
                .query(Long::class.java)
                .single()
            processed.takeIf { it == 3L }
        }
        assertRepeatsLeftBalanceAndSource(topupId, creditedAt)
        assertBalanceInvariant()
    }

    private fun assertCreditedOnceAfterFailure(topupId: String): Any? {
        val credited = jdbc.sql(
            "SELECT status, source, failure_reason, failed_at, credited_at FROM topups WHERE id = :id",
        )
            .param("id", topupId.toLong())
            .query { rs, _ ->
                CreditedState(
                    status = rs.getString("status"),
                    source = rs.getString("source"),
                    failureReason = rs.getString("failure_reason"),
                    failedAt = rs.getObject("failed_at"),
                    creditedAt = rs.getObject("credited_at"),
                )
            }
            .single()
        assertThat(credited.status).isEqualTo("CREDITED")
        assertThat(credited.source).isEqualTo("WEBHOOK")
        assertThat(credited.failureReason).isNull()
        assertThat(credited.failedAt).isNull()
        assertThat(credited.creditedAt).isNotNull()
        assertThat(balanceOf("roman")).isEqualTo(4000)
        assertThat(count("ledger_entries")).isEqualTo(1)
        return credited.creditedAt
    }

    private fun assertRepeatsLeftBalanceAndSource(topupId: String, creditedAt: Any?) {
        assertThat(inboxCount(topupId)).isEqualTo(3)
        assertThat(balanceOf("roman")).isEqualTo(4000)
        assertThat(count("ledger_entries")).isEqualTo(1)
        val afterRepeats = jdbc.sql("SELECT source, credited_at FROM topups WHERE id = :id")
            .param("id", topupId.toLong())
            .query { rs, _ -> rs.getString("source") to rs.getObject("credited_at") }
            .single()
        assertThat(afterRepeats.first).isEqualTo("WEBHOOK")
        assertThat(afterRepeats.second).isEqualTo(creditedAt)
    }

    @Test
    fun `вебхук с неверной подписью отклоняется 401 и не сохраняется`() {
        val body = webhookBody(reference = "1", amountMinor = 5000)
        val wrongSecret = signWebhook("another-secret", body)
        assertRejected(body, wrongSecret, 401, "INVALID_SIGNATURE")

        val tampered = webhookBody(reference = "2", amountMinor = 5000)
        val validForOtherBody = signWebhook(secret, body)
        assertRejected(tampered, validForOtherBody, 401, "INVALID_SIGNATURE")

        val missing = mockMvc.post("/api/operator/webhooks") {
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andReturn()
        assertThat(missing.response.status).isEqualTo(401)
        assertThat(JSON.readTree(missing.response.contentAsString).get("code").asString())
            .isEqualTo("INVALID_SIGNATURE")
        assertThat(count("webhook_events")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `повторная доставка того же события идемпотентна — одна строка inbox и одна проводка`() {
        val topupId = createTopup(amountMinor = 5000)
        val body = webhookBody(reference = topupId, amountMinor = 5000)
        assertThat(sendWebhook(body).response.status).isEqualTo(200)
        assertThat(sendWebhook(body).response.status).isEqualTo(200)

        awaitTopupStatus(topupId, "CREDITED")
        awaitUntil("событие обработано") {
            inboxEvent(topupId).processedAt
        }
        assertThat(count("webhook_events")).isEqualTo(1)
        assertThat(count("ledger_entries")).isEqualTo(1)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertBalanceInvariant()
    }

    @Test
    fun `вебхук по неизвестной ссылке — результат UNKNOWN без повтора`() {
        val body = webhookBody(type = "payment.confirmed", reference = "999999", amountMinor = 5000)
        assertThat(sendWebhook(body).response.status).isEqualTo(200)

        val event = awaitUntil("событие неизвестной ссылки обработано как UNKNOWN") {
            val row = jdbc.sql(
                "SELECT status, result, attempts, processed_at FROM webhook_events",
            )
                .query { rs, _ ->
                    EventState(
                        status = rs.getString("status"),
                        result = rs.getString("result"),
                        attempts = rs.getInt("attempts"),
                        processedAt = rs.getObject("processed_at"),
                    )
                }
                .single()
            row.takeIf { it.processedAt != null }
        }
        assertThat(event.status).isEqualTo("QUEUED")
        assertThat(event.result).isEqualTo("UNKNOWN")
        assertThat(event.attempts).isEqualTo(0)
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `событие с корректной подписью, но неверным телом — 400 и не сохраняется`() {
        val body = """{"event_id":"e1","type":"payment.unknown","operation_id":"o1","reference":"1"}"""
        val response = sendWebhook(body)
        assertThat(response.response.status).isEqualTo(400)
        assertThat(JSON.readTree(response.response.contentAsString).get("code").asString())
            .isEqualTo("INVALID_REQUEST")
        assertThat(count("webhook_events")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `NFR-02 — событие в inbox обрабатывается воркером без участия запроса`() {
        val topupId = insertTopup("roman", "durable-key", 3500, "PROCESSING").toString()
        val eventId = UUID.randomUUID().toString()
        jdbc.sql(
            """
            INSERT INTO webhook_events (operator_event_id, event_type, operation_id, reference, body,
                                        next_attempt_at)
            VALUES (:event_id, 'payment.confirmed', :operation_id, :reference, '{}', now())
            """.trimIndent(),
        )
            .param("event_id", eventId)
            .param("operation_id", UUID.randomUUID().toString())
            .param("reference", topupId)
            .update()

        awaitTopupStatus(topupId, "CREDITED")
        val event = inboxEventByEventId(eventId)
        assertThat(event.processedAt).isNotNull()
        assertThat(event.result).isEqualTo("OK")
        assertThat(balanceOf("roman")).isEqualTo(3500)
        assertThat(count("ledger_entries")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `ошибка обработки повторяется и после исчерпания попыток становится DEAD`() {
        // Покупатель без счёта: зачисление падает на обновлении accounts и откатывает транзакцию.
        jdbc.sql("INSERT INTO customers (id, name, initials) VALUES ('broken', 'Без счёта', 'Б')").update()
        val topupId = insertTopup("broken", "dead-key", 2500, "PROCESSING")
        val eventId = UUID.randomUUID().toString()
        jdbc.sql(
            """
            INSERT INTO webhook_events (operator_event_id, event_type, operation_id, reference, body,
                                        next_attempt_at)
            VALUES (:event_id, 'payment.confirmed', :operation_id, :reference, '{}', now())
            """.trimIndent(),
        )
            .param("event_id", eventId)
            .param("operation_id", UUID.randomUUID().toString())
            .param("reference", topupId.toString())
            .update()

        val event = awaitUntil("событие стало DEAD после 5 попыток", timeout = Duration.ofSeconds(10)) {
            val row = inboxEventByEventId(eventId)
            row.takeIf { it.status == "DEAD" }
        }
        assertThat(event.attempts).isEqualTo(5)
        assertThat(event.result).isNull()
        assertThat(event.processedAt).isNull()
        val topupStatus = jdbc.sql("SELECT status FROM topups WHERE id = :id")
            .param("id", topupId)
            .query(String::class.java)
            .single()
        assertThat(topupStatus).isEqualTo("PROCESSING")
        assertThat(count("ledger_entries")).isEqualTo(0)
        assertBalanceInvariant()
    }

    private fun createTopup(amountMinor: Long, method: String = "CARD"): String {
        val result = mockMvc.post("/api/topups") {
            header("X-Customer-Id", "roman")
            header("Idempotency-Key", "key-${UUID.randomUUID()}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"amount_minor":$amountMinor,"method":"$method"}"""
        }.andReturn()
        assertThat(result.response.status).isEqualTo(201)
        return JSON.readTree(result.response.contentAsString).get("id").asString()
    }

    private fun sendWebhook(body: String): MvcResult = mockMvc.post("/api/operator/webhooks") {
        header("X-Operator-Signature", signWebhook(secret, body))
        contentType = MediaType.APPLICATION_JSON
        content = body
    }.andReturn()

    private fun assertRejected(body: String, signature: String, status: Int, code: String) {
        val result = mockMvc.post("/api/operator/webhooks") {
            header("X-Operator-Signature", signature)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andReturn()
        assertThat(result.response.status).isEqualTo(status)
        assertThat(JSON.readTree(result.response.contentAsString).get("code").asString()).isEqualTo(code)
    }

    private fun awaitTopupStatus(topupId: String, expected: String) {
        awaitUntil("пополнение $topupId в статусе $expected") {
            jdbc.sql("SELECT status FROM topups WHERE id = :id")
                .param("id", topupId.toLong())
                .query(String::class.java)
                .optional()
                .orElse(null)
                ?.takeIf { it == expected }
        }
    }

    private fun inboxEvent(topupId: String): EventState = jdbc.sql(
        "SELECT status, result, attempts, processed_at FROM webhook_events WHERE reference = :reference",
    )
        .param("reference", topupId)
        .query { rs, _ ->
            EventState(
                status = rs.getString("status"),
                result = rs.getString("result"),
                attempts = rs.getInt("attempts"),
                processedAt = rs.getObject("processed_at"),
            )
        }
        .single()

    private fun inboxEventByEventId(eventId: String): EventState = jdbc.sql(
        "SELECT status, result, attempts, processed_at FROM webhook_events WHERE operator_event_id = :event_id",
    )
        .param("event_id", eventId)
        .query { rs, _ ->
            EventState(
                status = rs.getString("status"),
                result = rs.getString("result"),
                attempts = rs.getInt("attempts"),
                processedAt = rs.getObject("processed_at"),
            )
        }
        .single()

    private fun inboxCount(topupId: String): Long = jdbc.sql(
        "SELECT COUNT(*) FROM webhook_events WHERE reference = :reference",
    )
        .param("reference", topupId)
        .query(Long::class.java)
        .single()

    private fun balanceOf(customerId: String): Long = jdbc.sql(
        "SELECT balance_minor FROM accounts WHERE customer_id = :customer_id",
    )
        .param("customer_id", customerId)
        .query(Long::class.java)
        .single()

    private fun count(table: String): Long =
        jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private data class TopupState(
        val status: String,
        val source: String?,
        val creditedAt: Any?,
        val reconciliationRunId: Any?,
        val failureReason: String?,
        val paidAt: Any?,
    )

    private data class FailedState(
        val status: String,
        val failureReason: String?,
        val failedAt: Any?,
        val source: String?,
        val creditedAt: Any?,
    )

    private data class CreditedState(
        val status: String,
        val source: String?,
        val failureReason: String?,
        val failedAt: Any?,
        val creditedAt: Any?,
    )

    private data class EventState(
        val status: String,
        val result: String?,
        val attempts: Int,
        val processedAt: Any?,
    )

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
