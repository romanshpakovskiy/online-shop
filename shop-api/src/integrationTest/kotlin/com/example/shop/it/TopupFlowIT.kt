package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Сценарий 3.1 architecture.md на настоящих приложениях: создание пополнения,
 * подтверждение оплаты, сканер мока, настоящий подписанный вебхук и зачисление
 * воркером inbox (AC-01, AC-02, AC-03, AC-04, AC-05).
 */
internal class TopupFlowIT : IntegrationTestBase() {

    @BeforeEach
    fun createCustomer() {
        insertCustomer("roman", "Роман", "Р")
    }

    @Test
    fun `AC-01 — повтор ключа не создаёт второе пополнение`() {
        val key = "key-${UUID.randomUUID()}"
        val first = shop.createTopup("roman", key, 5000, method = "APPLE_PAY")
        assertThat(first.status).isEqualTo(201)
        val created = first.json()
        assertThat(created.properties().asSequence().map { it.key }.toSet()).containsExactlyInAnyOrder(
            "id", "customer_id", "amount_minor", "method", "status", "source", "failure_reason",
            "reconciliation_run_id", "created_at", "paid_at", "credited_at", "failed_at",
        )
        val topupId = created.get("id").asString()
        assertThat(created.get("customer_id").asString()).isEqualTo("roman")
        assertThat(created.get("amount_minor").asLong()).isEqualTo(5000)
        assertThat(created.get("method").asString()).isEqualTo("APPLE_PAY")
        assertThat(created.get("status").asString()).isEqualTo("PROCESSING")
        assertThat(created.get("source").isNull).isTrue()
        assertThat(created.get("failure_reason").isNull).isTrue()
        assertThat(created.get("reconciliation_run_id").isNull).isTrue()
        assertThat(created.get("created_at").asString()).isNotBlank()
        assertThat(created.get("paid_at").isNull).isTrue()
        assertThat(created.get("credited_at").isNull).isTrue()
        assertThat(created.get("failed_at").isNull).isTrue()

        val registered = operator.operationByReference(topupId)
        assertThat(registered.status).isEqualTo(200)
        val operation = registered.json()
        assertThat(operation.get("reference").asString()).isEqualTo(topupId)
        assertThat(operation.get("amount_minor").asLong()).isEqualTo(5000)
        assertThat(operation.get("method").asString()).isEqualTo("APPLE_PAY")
        assertThat(operation.get("status").asString()).isEqualTo("PENDING")

        val repeated = shop.createTopup("roman", key, 5000, method = "APPLE_PAY")
        assertThat(repeated.status).isEqualTo(200)
        assertThat(repeated.json().get("id").asString()).isEqualTo(topupId)
        assertThat(operatorCount("payments")).isEqualTo(1)
        assertThat(shopCount("topups")).isEqualTo(1)

        val account = shop.account("roman").json()
        assertThat(account.get("available_minor").asLong()).isEqualTo(0)
        assertThat(account.get("pending_minor").asLong()).isEqualTo(5000)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-02 — опрос состояния получает новый этап по ETag и 304 без изменений`() {
        val created = shop.createTopup("roman", "key-${UUID.randomUUID()}", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()

        val initial = shop.getTopup("roman", topupId)
        assertThat(initial.status).isEqualTo(200)
        val initialEtag = requireNotNull(initial.header("ETag")) { "GET /api/topups/{id} обязан вернуть ETag" }
        assertThat(initial.json().get("status").asString()).isEqualTo("PROCESSING")
        assertThat(initial.json().get("created_at").asString()).isNotBlank()

        val unchanged = shop.getTopup("roman", topupId, ifNoneMatch = initialEtag)
        assertThat(unchanged.status).isEqualTo(304)
        assertThat(unchanged.body).isEmpty()

        val confirmed = shop.confirmTopup("roman", topupId)
        assertThat(confirmed.status).isEqualTo(200)
        val paidAt = Instant.parse(confirmed.json().get("paid_at").asString())

        val afterConfirm = shop.getTopup("roman", topupId)
        assertThat(afterConfirm.status).isEqualTo(200)
        val afterConfirmEtag = requireNotNull(afterConfirm.header("ETag"))
        assertThat(afterConfirmEtag).isNotEqualTo(initialEtag)
        assertThat(shop.getTopup("roman", topupId, ifNoneMatch = initialEtag).status).isEqualTo(200)
        assertThat(shop.getTopup("roman", topupId, ifNoneMatch = afterConfirmEtag).status).isEqualTo(304)

        val credited = awaitUntil(
            "пополнение переходит в CREDITED при опросе GET /api/topups/{id}",
            timeout = Duration.ofSeconds(5),
        ) {
            val response = shop.getTopup("roman", topupId)
            response.takeIf {
                it.status == 200 && it.json().get("status").asString() == "CREDITED"
            }
        }
        val body = credited.json()
        val finalEtag = requireNotNull(credited.header("ETag"))
        assertThat(finalEtag).isNotEqualTo(afterConfirmEtag)
        val createdAt = Instant.parse(body.get("created_at").asString())
        val creditedAt = Instant.parse(body.get("credited_at").asString())
        assertThat(body.get("paid_at").isNull).isFalse()
        assertThat(Instant.parse(body.get("paid_at").asString())).isEqualTo(paidAt)
        assertThat(createdAt).isBeforeOrEqualTo(paidAt)
        assertThat(paidAt).isBeforeOrEqualTo(creditedAt)
        assertThat(shop.getTopup("roman", topupId, ifNoneMatch = finalEtag).status).isEqualTo(304)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-03 — вебхук зачисляет с источником «вебхук», сверка не участвует`() {
        val created = shop.createTopup("roman", "key-${UUID.randomUUID()}", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()
        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)

        val topup = awaitUntil("пополнение зачислено по вебхуку") {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        assertThat(topup.source).isEqualTo("WEBHOOK")
        assertThat(topup.reconciliationRunId).isNull()
        assertThat(topup.failureReason).isNull()
        assertThat(topup.creditedAt).isNotNull()
        assertThat(topup.paidAt).isNotNull()
        assertThat(shopCount("reconciliation_runs")).isEqualTo(0)

        val event = shopJdbc.sql(
            "SELECT event_type, result, attempts, received_at, processed_at FROM webhook_events WHERE reference = :ref",
        )
            .param("ref", topupId)
            .query { rs, _ ->
                WebhookRow(
                    eventType = rs.getString("event_type"),
                    result = rs.getString("result"),
                    attempts = rs.getInt("attempts"),
                    receivedAt = rs.getObject("received_at", OffsetDateTime::class.java).toInstant(),
                    processedAt = rs.getObject("processed_at", OffsetDateTime::class.java)?.toInstant(),
                )
            }
            .single()
        assertThat(event.eventType).isEqualTo("payment.confirmed")
        assertThat(event.result).isEqualTo("OK")
        assertThat(event.attempts).isEqualTo(0)
        val processedAt = requireNotNull(event.processedAt)
        val processingTime = Duration.between(event.receivedAt, processedAt)
        assertThat(processingTime.toMillis())
            .describedAs("зачисление не позднее 5 секунд после получения вебхука")
            .isBetween(0, 5000)

        assertThat(balanceOf("roman")).isEqualTo(5000)
        val ledger = jdbcLedgerForTopup(topupId)
        assertThat(ledger).containsExactly(Triple("TOPUP", 5000L, 5000L))
        assertThat(awaitUntil("операция у оператора SUCCESS") {
            operator.operationByReference(topupId).json().takeIf { it.get("status").asString() == "SUCCESS" }
        }.get("reference").asString()).isEqualTo(topupId)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-04 — отказ оператора ставит «Не прошло», баланс не меняется`() {
        val created = shop.createTopup("roman", "key-${UUID.randomUUID()}", 5000, method = "APPLE_PAY")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()

        val failed = operator.failPayment(topupId)
        assertThat(failed.status).isEqualTo(200)
        assertThat(failed.json().get("status").asString()).isEqualTo("FAILED")

        val topup = awaitUntil("вебхук отказа перевёл пополнение в FAILED") {
            topupDb(topupId)?.takeIf { it.status == "FAILED" }
        }
        assertThat(topup.source).isNull()
        assertThat(topup.failureReason).isEqualTo("DECLINED")
        assertThat(topup.failedAt).isNotNull()
        assertThat(topup.creditedAt).isNull()
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertThat(shopCount("ledger_entries")).isEqualTo(0)

        val eventType = shopJdbc.sql("SELECT event_type FROM webhook_events WHERE reference = :ref")
            .param("ref", topupId)
            .query(String::class.java)
            .single()
        assertThat(eventType).isEqualTo("payment.failed")

        val viaApi = shop.getTopup("roman", topupId)
        assertThat(viaApi.status).isEqualTo(200)
        assertThat(viaApi.json().get("status").asString()).isEqualTo("FAILED")
        assertThat(viaApi.json().get("failure_reason").asString()).isEqualTo("DECLINED")
        val account = shop.account("roman").json()
        assertThat(account.get("available_minor").asLong()).isEqualTo(0)
        assertThat(account.get("pending_minor").asLong()).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-05 — оба канала мока дают согласованные сведения о платеже`() {
        val created = shop.createTopup("roman", "key-${UUID.randomUUID()}", 2500, method = "GOOGLE_PAY")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()

        val beforeConfirm = operator.operationByReference(topupId)
        assertThat(beforeConfirm.status).isEqualTo(200)
        val operation = beforeConfirm.json()
        val operationId = operation.get("operation_id").asString()
        assertThat(operation.get("reference").asString()).isEqualTo(topupId)
        assertThat(operation.get("amount_minor").asLong()).isEqualTo(2500)
        assertThat(operation.get("method").asString()).isEqualTo("GOOGLE_PAY")
        assertThat(operation.get("status").asString()).isEqualTo("PENDING")

        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)
        val succeeded = awaitUntil("операция доведена сканером мока до SUCCESS") {
            operator.operationByReference(topupId).json().takeIf { it.get("status").asString() == "SUCCESS" }
        }
        assertThat(succeeded.get("operation_id").asString()).isEqualTo(operationId)

        val topup = awaitUntil("магазин зачислил пополнение по вебхуку") {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        assertThat(topup.source).isEqualTo("WEBHOOK")

        val listed = operator.listOperations(updatedSince = Instant.EPOCH.toString())
        assertThat(listed.status).isEqualTo(200)
        val listedOperation = requireNotNull(
            listed.json().get("items").values().singleOrNull { it.get("reference").asString() == topupId },
        ) { "операция $topupId должна быть в списке операций мока" }
        assertThat(listedOperation.get("operation_id").asString()).isEqualTo(operationId)
        assertThat(listedOperation.get("status").asString()).isEqualTo("SUCCESS")

        val byId = operator.operationById(operationId)
        assertThat(byId.status).isEqualTo(200)
        assertThat(byId.json().get("reference").asString()).isEqualTo(topupId)

        val webhookEvents = shopJdbc.sql("SELECT COUNT(*) FROM webhook_events WHERE reference = :ref")
            .param("ref", topupId)
            .query(Long::class.java)
            .single()
        assertThat(webhookEvents).isEqualTo(1)
        assertThat(balanceOf("roman")).isEqualTo(2500)
        assertBalanceInvariant()
    }

    private fun jdbcLedgerForTopup(topupId: String): List<Triple<String, Long, Long>> = shopJdbc.sql(
        """
        SELECT entry_type, amount_minor, balance_after_minor
          FROM ledger_entries
         WHERE topup_id = :topup_id
        """.trimIndent(),
    )
        .param("topup_id", topupId.toLong())
        .query { rs, _ ->
            Triple(rs.getString("entry_type"), rs.getLong("amount_minor"), rs.getLong("balance_after_minor"))
        }
        .list()

    private data class WebhookRow(
        val eventType: String,
        val result: String?,
        val attempts: Int,
        val receivedAt: Instant,
        val processedAt: Instant?,
    )
}
