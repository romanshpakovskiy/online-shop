package com.example.shop.reconciliation

import com.example.shop.reconciliation.logic.RECONCILIATION_ADVISORY_LOCK_KEY
import com.example.shop.reconciliation.logic.ReconciliationRunStatus
import com.example.shop.reconciliation.logic.ReconciliationService
import com.example.shop.support.IntegrationTestBase
import com.example.shop.support.OperatorStubServer
import com.example.shop.support.awaitUntil
import com.example.shop.support.signWebhook
import com.example.shop.support.webhookBody
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/**
 * Сверка с оператором (AC-06, AC-07, AC-08, NFR-02): восстановление пропущенного
 * пополнения, защита от позднего и повторного вебхука, журнал и список восстановленных,
 * продолжение после перезапуска посреди цикла.
 */
internal class ReconciliationFlowTest : IntegrationTestBase() {

    @Autowired
    private lateinit var reconciliation: ReconciliationService

    @Autowired
    private lateinit var dataSource: DataSource

    private val stub: OperatorStubServer get() = OperatorStubServer.shared
    private val secret: String get() = OperatorStubServer.TEST_WEBHOOK_SECRET

    @BeforeEach
    fun createCustomer() {
        insertCustomer(id = "roman", name = "Роман", initials = "Р")
    }

    @Test
    fun `AC-06 — сверка восстанавливает пропущенное пополнение и записывает цикл`() {
        val topupId = createTopup(amountMinor = 5000)
        stub.markSucceeded(topupId)
        assertThat(topupStatus(topupId)).isEqualTo("PROCESSING")

        val summary = requireNotNull(reconciliation.runScheduledCycle()) { "цикл сверки не выполнен" }
        assertThat(summary.status).isEqualTo(ReconciliationRunStatus.DONE)

        val topup = topupState(topupId)
        assertThat(topup.status).isEqualTo("CREDITED")
        assertThat(topup.source).isEqualTo("RECONCILIATION")
        assertThat(topup.reconciliationRunId).isEqualTo(summary.runId)
        assertThat(topup.creditedAt).isNotNull()
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(count("ledger_entries")).isEqualTo(1)

        val run = runState(summary.runId)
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

        val operation = requireNotNull(stub.operationFor(topupId))
        val watermark = readWatermark()
        assertThat(watermark.first).isEqualTo(operation.updatedAt)
        assertThat(watermark.second).isEqualTo(operation.seq)

        assertBalanceInvariant()
    }

    @Test
    fun `AC-07 — поздний и повторный вебхук не меняют баланс и источник`() {
        val topupId = createTopup(amountMinor = 5000)
        stub.markSucceeded(topupId)
        val summary = requireNotNull(reconciliation.runScheduledCycle())
        val credited = topupState(topupId)
        assertThat(credited.source).isEqualTo("RECONCILIATION")
        assertThat(credited.reconciliationRunId).isEqualTo(summary.runId)
        val creditedAt = credited.creditedAt
        val operationId = requireNotNull(stub.operationIdFor(topupId))

        val body = webhookBody(
            type = "payment.confirmed",
            operationId = operationId,
            reference = topupId,
            amountMinor = 5000,
            method = "CARD",
        )
        assertThat(sendWebhook(body).response.status).isEqualTo(200)
        assertThat(sendWebhook(body).response.status).isEqualTo(200)

        val repeatedBody = webhookBody(
            type = "payment.confirmed",
            operationId = operationId,
            reference = topupId,
            amountMinor = 5000,
            method = "CARD",
        )
        assertThat(sendWebhook(repeatedBody).response.status).isEqualTo(200)

        awaitUntil("поздние вебхуки обработаны") {
            jdbc.sql("SELECT COUNT(*) FROM webhook_events WHERE processed_at IS NOT NULL")
                .query(Long::class.java)
                .single()
                .takeIf { it == 2L }
        }
        val after = topupState(topupId)
        assertThat(after.status).isEqualTo("CREDITED")
        assertThat(after.source).isEqualTo("RECONCILIATION")
        assertThat(after.reconciliationRunId).isEqualTo(summary.runId)
        assertThat(after.creditedAt).isEqualTo(creditedAt)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(count("ledger_entries")).isEqualTo(1)
        assertThat(count("reconciliation_runs")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `AC-08 — восстановленные доступны списком с номером цикла и временем`() {
        val restoredId = createTopup(amountMinor = 5000)
        stub.markSucceeded(restoredId)
        val summary = requireNotNull(reconciliation.runScheduledCycle())

        val webhookId = createTopup(amountMinor = 2000)
        val body = webhookBody(
            type = "payment.confirmed",
            operationId = requireNotNull(stub.operationIdFor(webhookId)),
            reference = webhookId,
            amountMinor = 2000,
            method = "CARD",
        )
        assertThat(sendWebhook(body).response.status).isEqualTo(200)
        awaitUntil("пополнение по вебхуку зачислено") {
            topupStatus(webhookId).takeIf { it == "CREDITED" }
        }
        val creditedAt = requireNotNull(topupState(restoredId).creditedAt)
        assertRestoredItem(restoredId = restoredId, runId = summary.runId, creditedAt = creditedAt)

        val secondRun = requireNotNull(reconciliation.runScheduledCycle())
        assertRunsJournal(secondRunId = secondRun.runId)
        assertBalanceInvariant()
    }

    private fun assertRestoredItem(restoredId: String, runId: Long, creditedAt: Instant) {
        val restoredResult = mockMvc.get("/api/reconciliation/restored") {
            param("from", creditedAt.minus(Duration.ofMinutes(1)).toString())
            param("to", creditedAt.plus(Duration.ofMinutes(1)).toString())
        }.andReturn()
        assertThat(restoredResult.response.status).isEqualTo(200)
        val restored = JSON.readTree(restoredResult.response.contentAsString)
        assertThat(restored.size()).isEqualTo(1)
        val item = restored.get(0)
        assertThat(item.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder("topup_id", "amount_minor", "reconciliation_run_id", "credited_at")
        assertThat(item.get("topup_id").asString()).isEqualTo(restoredId)
        assertThat(item.get("amount_minor").asLong()).isEqualTo(5000)
        assertThat(item.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())
        assertThat(Instant.parse(item.get("credited_at").asString())).isEqualTo(creditedAt)

        val outside = mockMvc.get("/api/reconciliation/restored") {
            param("to", creditedAt.minus(Duration.ofMinutes(2)).toString())
        }.andReturn()
        assertThat(JSON.readTree(outside.response.contentAsString).size()).isEqualTo(0)
    }

    private fun assertRunsJournal(secondRunId: Long) {
        val runsResult = mockMvc.get("/api/reconciliation/runs") {
            param("limit", "1")
        }.andReturn()
        assertThat(runsResult.response.status).isEqualTo(200)
        val runs = JSON.readTree(runsResult.response.contentAsString)
        assertThat(runs.size()).isEqualTo(1)
        val run = runs.get(0)
        assertThat(run.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder(
                "id", "trigger", "status", "started_at", "finished_at",
                "scanned", "credited", "failed", "expired", "unknown", "error",
            )
        assertThat(run.get("id").asString()).isEqualTo(secondRunId.toString())
        assertThat(run.get("trigger").asString()).isEqualTo("SCHEDULED")
        assertThat(run.get("status").asString()).isEqualTo("DONE")
        assertThat(run.get("started_at").asString()).isNotBlank()
        assertThat(run.get("finished_at").asString()).isNotBlank()
        assertThat(run.get("error").isNull).isTrue()

        val allRuns = mockMvc.get("/api/reconciliation/runs") {
            param("limit", "10")
        }.andReturn()
        assertThat(JSON.readTree(allRuns.response.contentAsString).size()).isEqualTo(2)
    }

    @Test
    fun `NFR-02 — цикл, прерванный перезапуском, не блокирует сверку`() {
        val topupId = createTopup(amountMinor = 5000)
        stub.markSucceeded(topupId)
        val staleStartedAt = Instant.now().minus(Duration.ofMinutes(2))
        val staleRunId = jdbc.sql(
            """
            INSERT INTO reconciliation_runs (trigger_type, status, started_at)
            VALUES ('SCHEDULED', 'RUNNING', :started_at)
            RETURNING id
            """.trimIndent(),
        )
            .param("started_at", com.example.shop.shared.JdbcTime.toDb(staleStartedAt))
            .query(Long::class.java)
            .single()

        val summary = requireNotNull(reconciliation.runScheduledCycle()) { "сверка заблокирована брошенным циклом" }
        assertThat(summary.runId).isNotEqualTo(staleRunId)
        assertThat(summary.status).isEqualTo(ReconciliationRunStatus.DONE)

        val stale = runState(staleRunId)
        assertThat(stale.status).isEqualTo("ERROR")
        assertThat(stale.finishedAt).isNotNull()
        assertThat(stale.error).isEqualTo("прерван перезапуском")

        val topup = topupState(topupId)
        assertThat(topup.status).isEqualTo("CREDITED")
        assertThat(topup.source).isEqualTo("RECONCILIATION")
        assertThat(topup.reconciliationRunId).isEqualTo(summary.runId)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertBalanceInvariant()
    }

    @Test
    fun `сверка читает окно от водяного знака с перекрытием пять минут`() {
        val first = createTopup(amountMinor = 3000)
        val anchor = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        stub.markSucceeded(first, at = anchor)
        requireNotNull(reconciliation.runScheduledCycle())
        assertThat(readWatermark().first).isEqualTo(anchor)

        val insideOverlap = createTopup(amountMinor = 2000)
        stub.markSucceeded(insideOverlap, at = anchor.minus(Duration.ofMinutes(1)))
        val outsideOverlap = createTopup(amountMinor = 1000)
        stub.markSucceeded(outsideOverlap, at = anchor.minus(Duration.ofMinutes(10)))

        requireNotNull(reconciliation.runScheduledCycle())
        assertThat(topupStatus(first)).isEqualTo("CREDITED")
        assertThat(topupStatus(insideOverlap)).isEqualTo("CREDITED")
        assertThat(topupStatus(outsideOverlap)).isEqualTo("PROCESSING")
        assertThat(readWatermark().first).isEqualTo(anchor)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertBalanceInvariant()
    }

    @Test
    fun `зависшие пополнения проверяются у оператора по ссылке`() {
        val watermarkAt = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        jdbc.sql(
            "UPDATE reconciliation_state SET watermark_updated_at = :at, watermark_seq = :seq WHERE id = 1",
        )
            .param("at", com.example.shop.shared.JdbcTime.toDb(watermarkAt))
            .param("seq", 1000L)
            .update()
        val oldOperationAt = watermarkAt.minus(Duration.ofMinutes(10))

        val succeedId = createTopup(amountMinor = 5000)
        stub.markSucceeded(succeedId, at = oldOperationAt)
        val failedId = createTopup(amountMinor = 4000)
        stub.markFailed(failedId, at = oldOperationAt)
        val pendingId = createTopup(amountMinor = 3000)
        stub.touchOperation(pendingId, oldOperationAt)
        val missingId = insertTopup("roman", "missing-key", 2500, "PROCESSING").toString()
        val freshId = insertTopup("roman", "fresh-key", 1500, "PROCESSING").toString()

        val oldCreatedAt = Instant.now().minus(Duration.ofMinutes(15))
        ageTopup(succeedId, oldCreatedAt)
        ageTopup(failedId, oldCreatedAt)
        ageTopup(pendingId, oldCreatedAt)
        ageTopup(missingId, oldCreatedAt)

        val summary = requireNotNull(reconciliation.runScheduledCycle())
        assertThat(summary.counters.scanned).isEqualTo(4)
        assertThat(summary.counters.credited).isEqualTo(1)
        assertThat(summary.counters.failed).isEqualTo(2)
        assertThat(summary.counters.expired).isEqualTo(1)
        assertThat(summary.counters.unknown).isEqualTo(0)

        assertThat(topupState(succeedId).source).isEqualTo("RECONCILIATION")
        assertThat(topupState(failedId).status).isEqualTo("FAILED")
        assertThat(topupState(failedId).failureReason).isEqualTo("DECLINED")
        assertThat(topupState(pendingId).status).isEqualTo("FAILED")
        assertThat(topupState(pendingId).failureReason).isEqualTo("EXPIRED")
        assertThat(topupState(missingId).status).isEqualTo("FAILED")
        assertThat(topupState(missingId).failureReason).isEqualTo("NOT_FOUND")
        assertThat(topupStatus(freshId)).isEqualTo("PROCESSING")
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(count("ledger_entries")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `сверка читает операции оператора страницами по курсору`() {
        val anchor = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val ids = listOf(1000L, 2000L, 3000L).mapIndexed { index, amountMinor ->
            val id = createTopup(amountMinor = amountMinor)
            stub.markSucceeded(id, at = anchor.minus(Duration.ofMinutes(3L - index)))
            id
        }

        val summary = requireNotNull(reconciliation.runScheduledCycle())
        assertThat(summary.counters.scanned).isEqualTo(3)
        assertThat(summary.counters.credited).isEqualTo(3)
        ids.forEach { assertThat(topupStatus(it)).isEqualTo("CREDITED") }
        assertThat(stub.listCalls).hasSize(2)
        assertThat(readWatermark().first).isEqualTo(anchor.minus(Duration.ofMinutes(1)))
        assertThat(balanceOf("roman")).isEqualTo(6000)
        assertBalanceInvariant()
    }

    @Test
    fun `сверка не запускает второй цикл при занятой advisory-блокировке`() {
        withExclusiveAdvisoryLock {
            assertThat(reconciliation.runScheduledCycle()).isNull()
            assertThat(count("reconciliation_runs")).isEqualTo(0)
        }
        val after = requireNotNull(reconciliation.runScheduledCycle())
        assertThat(after.status).isEqualTo(ReconciliationRunStatus.DONE)
        assertBalanceInvariant()
    }

    private fun withExclusiveAdvisoryLock(block: () -> Unit) {
        val connection = dataSource.connection
        try {
            advisoryCall(connection, "SELECT pg_advisory_lock(?)")
            block()
        } finally {
            try {
                advisoryCall(connection, "SELECT pg_advisory_unlock(?)")
            } finally {
                connection.close()
            }
        }
    }

    private fun advisoryCall(connection: java.sql.Connection, sql: String) {
        connection.prepareStatement(sql).use { statement ->
            statement.setLong(1, RECONCILIATION_ADVISORY_LOCK_KEY)
            statement.executeQuery().use { rs -> rs.next() }
        }
    }

    private fun createTopup(amountMinor: Long): String {
        val result = mockMvc.post("/api/topups") {
            header("X-Customer-Id", "roman")
            header("Idempotency-Key", "key-${UUID.randomUUID()}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"amount_minor":$amountMinor,"method":"CARD"}"""
        }.andReturn()
        assertThat(result.response.status).isEqualTo(201)
        return JSON.readTree(result.response.contentAsString).get("id").asString()
    }

    private fun sendWebhook(body: String): MvcResult = mockMvc.post("/api/operator/webhooks") {
        header("X-Operator-Signature", signWebhook(secret, body))
        contentType = MediaType.APPLICATION_JSON
        content = body
    }.andReturn()

    private fun ageTopup(topupId: String, createdAt: Instant) {
        jdbc.sql("UPDATE topups SET created_at = :created_at WHERE id = :id")
            .param("created_at", com.example.shop.shared.JdbcTime.toDb(createdAt))
            .param("id", topupId.toLong())
            .update()
    }

    private fun topupStatus(topupId: String): String = jdbc.sql("SELECT status FROM topups WHERE id = :id")
        .param("id", topupId.toLong())
        .query(String::class.java)
        .single()

    private fun topupState(topupId: String): TopupState = jdbc.sql(
        "SELECT status, source, failure_reason, reconciliation_run_id, credited_at FROM topups WHERE id = :id",
    )
        .param("id", topupId.toLong())
        .query { rs, _ ->
            TopupState(
                status = rs.getString("status"),
                source = rs.getString("source"),
                failureReason = rs.getString("failure_reason"),
                reconciliationRunId = rs.getObject("reconciliation_run_id")?.let { (it as Number).toLong() },
                creditedAt = rs.getObject("credited_at", java.time.OffsetDateTime::class.java)?.toInstant(),
            )
        }
        .single()

    private fun runState(runId: Long): RunState = jdbc.sql(
        """
        SELECT trigger_type, status, started_at, finished_at, scanned, credited, failed, expired, unknown, error
          FROM reconciliation_runs WHERE id = :id
        """.trimIndent(),
    )
        .param("id", runId)
        .query { rs, _ ->
            RunState(
                trigger = rs.getString("trigger_type"),
                status = rs.getString("status"),
                startedAt = rs.getObject("started_at"),
                finishedAt = rs.getObject("finished_at"),
                scanned = rs.getInt("scanned"),
                credited = rs.getInt("credited"),
                failed = rs.getInt("failed"),
                expired = rs.getInt("expired"),
                unknown = rs.getInt("unknown"),
                error = rs.getString("error"),
            )
        }
        .single()

    private fun readWatermark(): Pair<Instant, Long> = jdbc.sql(
        "SELECT watermark_updated_at, watermark_seq FROM reconciliation_state WHERE id = 1",
    )
        .query { rs, _ ->
            rs.getObject("watermark_updated_at", java.time.OffsetDateTime::class.java).toInstant() to
                rs.getLong("watermark_seq")
        }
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
        val failureReason: String?,
        val reconciliationRunId: Long?,
        val creditedAt: Instant?,
    )

    private data class RunState(
        val trigger: String,
        val status: String,
        val startedAt: Any?,
        val finishedAt: Any?,
        val scanned: Int,
        val credited: Int,
        val failed: Int,
        val expired: Int,
        val unknown: Int,
        val error: String?,
    )

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
