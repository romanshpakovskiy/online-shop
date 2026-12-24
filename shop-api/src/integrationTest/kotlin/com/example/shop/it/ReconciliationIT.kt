package com.example.shop.it

import com.example.shop.it.support.JSON
import com.example.shop.it.support.arrayItems
import com.example.shop.it.support.awaitUntil
import com.example.shop.it.support.signWebhook
import com.example.shop.it.support.textOrNull
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode

/**
 * Сценарии 3.2 и 3.4 architecture.md на настоящем моке и настоящей PostgreSQL:
 * потерянный вебхук восстанавливается сверкой, журнал и список восстановленных
 * доступны через API, перезапуск посреди цикла не блокирует сверку и не приводит
 * к двойному зачислению (AC-06, AC-07, AC-08, NFR-03).
 */
internal class ReconciliationIT : IntegrationTestBase() {

    @Test
    fun `AC-07 — потерянный во время перезапуска вебхук восстановлен сверкой, поздний повтор не меняет баланс`() {
        insertCustomer("roman", "Роман", "Р")
        operator.setWebhookDrop(true)

        val created = shop.createTopup("roman", "flag-key", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()
        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)

        awaitOperatorStatus(topupId, "SUCCESS")
        val dropped = awaitDroppedDelivery(topupId)
        val oldEventId = dropped.get("event_id").asString()
        val oldPayload = dropped.get("payload").asString()
        assertThat(JSON.readTree(oldPayload).get("event_id").asString()).isEqualTo(oldEventId)
        assertThat(shopCount("webhook_events")).isEqualTo(0)
        assertThat(topupDb(topupId)?.status).isEqualTo("PROCESSING")

        // Процесс остановлен посреди цикла: в журнале остаётся RUNNING.
        val staleRunId = insertRunningReconciliationRun(Instant.now().minusMillis(500))
        assertThat(runDb(staleRunId)?.status).isEqualTo("RUNNING")

        // Перезапуск магазина на той же базе: состояние процесса потеряно, база осталась.
        restartShop(fastReconciliationConfig())

        val stale = awaitUntil("брошенный цикл сверки помечен ERROR после перезапуска") {
            runDb(staleRunId)?.takeIf { it.status == "ERROR" }
        }
        assertThat(stale.finishedAt).isNotNull()
        assertThat(stale.error).isEqualTo("прерван перезапуском")

        val credited = awaitUntil("сверка восстановила потерянное пополнение") {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        assertThat(credited.source).isEqualTo("RECONCILIATION")
        val runId = requireNotNull(credited.reconciliationRunId) { "у восстановленного пополнения нет номера цикла" }
        assertThat(runId).isNotEqualTo(staleRunId)
        val run = awaitUntil("цикл сверки $runId завершён") {
            runDb(runId)?.takeIf { it.status == "DONE" }
        }
        assertThat(run.trigger).isEqualTo("SCHEDULED")
        assertThat(run.status).isEqualTo("DONE")
        assertThat(run.startedAt).isNotNull()
        assertThat(run.finishedAt).isNotNull()
        assertThat(run.credited).isEqualTo(1)
        assertThat(run.error).isNull()

        val restoredBefore = restoredItem(topupId)
        assertThat(restoredBefore.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())
        assertThat(restoredBefore.get("amount_minor").asLong()).isEqualTo(5000)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(ledgerEntriesForTopup(topupId)).isEqualTo(1)

        // Потерянный вебхук доставляется ещё раз дважды: с прежним event_id и с новым.
        operator.setWebhookDrop(false)
        val oldDelivery = shop.sendWebhook(oldPayload, signWebhook(TEST_WEBHOOK_SECRET, oldPayload))
        assertThat(oldDelivery.status).isEqualTo(200)
        val redelivery = operator.redeliver(topupId)
        assertThat(redelivery.status).isEqualTo(200)
        val newEventId = redelivery.json().get("event_id").asString()
        assertThat(newEventId).isNotEqualTo(oldEventId)

        val processedEvents = awaitUntil("оба поздних вебхука обработаны воркером") {
            shopJdbc.sql(
                "SELECT operator_event_id, result FROM webhook_events WHERE processed_at IS NOT NULL",
            )
                .query { rs, _ -> rs.getString("operator_event_id") to rs.getString("result") }
                .list()
                .takeIf { it.size == 2 }
        }
        assertThat(processedEvents.map { it.first }).containsExactlyInAnyOrder(oldEventId, newEventId)
        assertThat(processedEvents.map { it.second }).containsOnly("OK")

        val afterRepeats = requireNotNull(topupDb(topupId))
        assertThat(afterRepeats.status).isEqualTo("CREDITED")
        assertThat(afterRepeats.source).isEqualTo("RECONCILIATION")
        assertThat(afterRepeats.reconciliationRunId).isEqualTo(runId)
        assertThat(afterRepeats.creditedAt).isEqualTo(credited.creditedAt)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(ledgerEntriesForTopup(topupId)).isEqualTo(1)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        val restoredAfter = restoredItem(topupId)
        assertThat(restoredAfter.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())
        assertBalanceInvariant()
    }

    @Test
    fun `AC-06 — сверка восстанавливает пропущенное пополнение и записывает цикл`() {
        insertCustomer("roman", "Роман", "Р")
        restartShop(fastReconciliationConfig())
        operator.setWebhookDrop(true)

        val created = shop.createTopup("roman", "auto-key", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()
        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)
        awaitOperatorStatus(topupId, "SUCCESS")
        awaitDroppedDelivery(topupId)

        val topup = awaitUntil("плановый цикл сверки восстановил пополнение") {
            topupDb(topupId)?.takeIf { it.status == "CREDITED" }
        }
        assertThat(topup.source).isEqualTo("RECONCILIATION")
        val runId = requireNotNull(topup.reconciliationRunId)
        val run = awaitUntil("цикл сверки $runId завершён") {
            runDb(runId)?.takeIf { it.status == "DONE" }
        }
        assertThat(run.trigger).isEqualTo("SCHEDULED")
        assertThat(run.status).isEqualTo("DONE")
        assertThat(run.startedAt).isNotNull()
        assertThat(run.finishedAt).isNotNull()
        assertThat(run.scanned).isGreaterThanOrEqualTo(1)
        assertThat(run.credited).isEqualTo(1)
        assertThat(run.failed).isEqualTo(0)
        assertThat(run.expired).isEqualTo(0)
        assertThat(run.unknown).isEqualTo(0)
        assertThat(run.error).isNull()

        val journal = shop.reconciliationRuns(limit = 100)
        assertThat(journal.status).isEqualTo(200)
        val journalRun = journal.json().arrayItems().singleOrNull { it.get("id").asString() == runId.toString() }
        assertThat(journalRun).isNotNull()
        assertThat(journalRun?.get("status")?.asString()).isEqualTo("DONE")
        assertThat(journalRun?.get("credited")?.asLong()).isEqualTo(1)
        assertThat(journalRun?.get("started_at")?.asString()).isNotBlank()
        assertThat(journalRun?.get("finished_at")?.asString()).isNotBlank()

        assertThat(shopCount("webhook_events")).isEqualTo(0)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-08 — восстановленные доступны списком с номером цикла и временем`() {
        insertCustomer("roman", "Роман", "Р")
        restartShop(fastReconciliationConfig())

        operator.setWebhookDrop(true)
        val restoredId = createTopup("roman", 2500)
        assertThat(shop.confirmTopup("roman", restoredId).status).isEqualTo(200)
        awaitOperatorStatus(restoredId, "SUCCESS")
        val restored = awaitUntil("сверка восстановила пополнение") {
            topupDb(restoredId)?.takeIf { it.status == "CREDITED" && it.source == "RECONCILIATION" }
        }
        val runId = requireNotNull(restored.reconciliationRunId)
        val creditedAt = requireNotNull(restored.creditedAt)
        awaitUntil("цикл сверки $runId завершён") {
            runDb(runId)?.takeIf { it.status == "DONE" }
        }

        // Возвращаем штатный (редкий) интервал сверки: второе пополнение должно
        // зачислиться вебхуком, чтобы проверить, что в списке восстановленных его нет.
        restartShop()
        operator.setWebhookDrop(false)
        val webhookTopup = createTopup("roman", 1000)
        assertThat(shop.confirmTopup("roman", webhookTopup).status).isEqualTo(200)
        awaitUntil("пополнение по вебхуку зачислено") {
            topupDb(webhookTopup)?.takeIf { it.status == "CREDITED" && it.source == "WEBHOOK" }
        }

        val restoredResponse = shop.restored(
            from = creditedAt.minus(Duration.ofMinutes(1)).toString(),
            to = creditedAt.plus(Duration.ofMinutes(1)).toString(),
        )
        assertThat(restoredResponse.status).isEqualTo(200)
        val items = restoredResponse.json().arrayItems()
        assertThat(items).hasSize(1)
        val item = items.single()
        assertThat(item.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder("topup_id", "amount_minor", "reconciliation_run_id", "credited_at")
        assertThat(item.get("topup_id").asString()).isEqualTo(restoredId)
        assertThat(item.get("amount_minor").asLong()).isEqualTo(2500)
        assertThat(item.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())
        assertThat(Instant.parse(item.get("credited_at").asString())).isEqualTo(creditedAt)

        val outsidePeriod = shop.restored(to = creditedAt.minus(Duration.ofMinutes(2)).toString())
        assertThat(outsidePeriod.status).isEqualTo(200)
        assertThat(outsidePeriod.json().arrayItems()).isEmpty()

        val runs = shop.reconciliationRuns(limit = 100)
        assertThat(runs.status).isEqualTo(200)
        val runNode = requireNotNull(
            runs.json().arrayItems().singleOrNull { it.get("id").asString() == runId.toString() },
        ) { "цикл $runId должен быть в журнале сверки" }
        assertThat(runNode.properties().asSequence().map { it.key }.toSet()).containsExactlyInAnyOrder(
            "id", "trigger", "status", "started_at", "finished_at",
            "scanned", "credited", "failed", "expired", "unknown", "error",
        )
        assertThat(runNode.get("trigger").asString()).isEqualTo("SCHEDULED")
        assertThat(runNode.get("status").asString()).isEqualTo("DONE")
        assertThat(runNode.get("started_at").asString()).isNotBlank()
        assertThat(runNode.get("finished_at").asString()).isNotBlank()
        assertThat(runNode.get("credited").asLong()).isEqualTo(1)
        assertThat(runNode.get("error").isNull).isTrue()

        assertThat(balanceOf("roman")).isEqualTo(3500)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-06 — ручная проверка «Проверить сейчас» зачисляет пополнение запуском MANUAL`() {
        insertCustomer("roman", "Роман", "Р")
        operator.setWebhookDrop(true)
        val topupId = createTopup("roman", 5000)
        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)
        awaitOperatorStatus(topupId, "SUCCESS")
        awaitDroppedDelivery(topupId)
        assertThat(topupDb(topupId)?.status).isEqualTo("PROCESSING")
        assertThat(shopCount("webhook_events")).isEqualTo(0)

        val refreshed = shop.refreshTopup("roman", topupId)
        assertThat(refreshed.status).isEqualTo(200)
        val body = refreshed.json()
        assertThat(body.get("status").asString()).isEqualTo("CREDITED")
        assertThat(body.get("source").asString()).isEqualTo("RECONCILIATION")
        val runId = requireNotNull(body.textOrNull("reconciliation_run_id")).toLong()
        val run = requireNotNull(runDb(runId))
        assertThat(run.trigger).isEqualTo("MANUAL")
        assertThat(run.status).isEqualTo("DONE")
        assertThat(run.scanned).isEqualTo(1)
        assertThat(run.credited).isEqualTo(1)
        assertThat(run.finishedAt).isNotNull()
        assertThat(run.error).isNull()
        assertThat(shopJdbc.sql("SELECT COUNT(*) FROM reconciliation_runs WHERE trigger_type = 'MANUAL'")
            .query(Long::class.java)
            .single()).isEqualTo(1)

        val restored = restoredItem(topupId)
        assertThat(restored.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(ledgerEntriesForTopup(topupId)).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-06 — повторная ручная проверка сверх лимита не обращается к оператору`() {
        insertCustomer("roman", "Роман", "Р")
        // Большое окно лимита: тест не зависит от того, что первый HTTP-вызов уложится в 2 секунды.
        restartShop(mapOf("reconciliation.refresh-limit" to "30s"))
        val topupId = createTopup("roman", 2000)

        val first = shop.refreshTopup("roman", topupId)
        assertThat(first.status).isEqualTo(200)
        assertThat(first.json().get("status").asString()).isEqualTo("PROCESSING")
        val firstRun = shopJdbc.sql("SELECT id FROM reconciliation_runs WHERE trigger_type = 'MANUAL'")
            .query(Long::class.java)
            .single()
        val run = requireNotNull(runDb(firstRun))
        assertThat(run.status).isEqualTo("DONE")
        assertThat(run.scanned).isEqualTo(1)
        assertThat(run.credited).isEqualTo(0)

        val second = shop.refreshTopup("roman", topupId)
        assertThat(second.status).isEqualTo(200)
        assertThat(second.json().get("status").asString()).isEqualTo("PROCESSING")
        assertThat(
            shopJdbc.sql("SELECT COUNT(*) FROM reconciliation_runs WHERE trigger_type = 'MANUAL'")
                .query(Long::class.java)
                .single(),
        )
            .describedAs("повторная проверка сверх лимита не создаёт новый запуск MANUAL")
            .isEqualTo(1)
        assertThat(topupDb(topupId)?.status).isEqualTo("PROCESSING")
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertThat(shopCount("ledger_entries")).isEqualTo(0)
        assertBalanceInvariant()
    }

    private fun createTopup(customerId: String, amountMinor: Long, method: String = "CARD"): String {
        val response = shop.createTopup(customerId, "key-${UUID.randomUUID()}", amountMinor, method)
        assertThat(response.status).isEqualTo(201)
        return response.json().get("id").asString()
    }

    private fun awaitOperatorStatus(topupId: String, expected: String): JsonNode =
        awaitUntil("операция $topupId у мока в статусе $expected") {
            val response = operator.operationByReference(topupId)
            if (response.status == 200) {
                response.json().takeIf { it.get("status").asString() == expected }
            } else {
                null
            }
        }

    private fun awaitDroppedDelivery(topupId: String): JsonNode =
        awaitUntil("потерянная доставка $topupId видна со статусом DROPPED") {
            val response = operator.deliveries(status = "DROPPED")
            if (response.status == 200) {
                response.json().get("items").values().singleOrNull { item ->
                    item.get("reference").asString() == topupId &&
                        item.get("status").asString() == "DROPPED"
                }
            } else {
                null
            }
        }

    private fun restoredItem(topupId: String): JsonNode =
        awaitUntil("пополнение $topupId есть в списке восстановленных") {
            val response = shop.restored()
            if (response.status == 200) {
                response.json().arrayItems().singleOrNull { it.get("topup_id").asString() == topupId }
            } else {
                null
            }
        }

    private fun ledgerEntriesForTopup(topupId: String): Long = shopJdbc.sql(
        "SELECT COUNT(*) FROM ledger_entries WHERE topup_id = :topup_id",
    )
        .param("topup_id", topupId.toLong())
        .query(Long::class.java)
        .single()
}
