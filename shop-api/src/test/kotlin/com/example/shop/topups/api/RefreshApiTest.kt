package com.example.shop.topups.api

import com.example.shop.support.IntegrationTestBase
import com.example.shop.support.OperatorStubServer
import com.example.shop.topups.logic.RefreshRateLimiter
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/**
 * POST /api/topups/{id}/refresh — «Проверить сейчас» (docs/architecture.md, §8):
 * ручная проверка у оператора, запись MANUAL в журнал сверки, лимит на пополнение,
 * границы доступа покупателя и ошибки оператора.
 */
internal class RefreshApiTest : IntegrationTestBase() {

    @Autowired
    private lateinit var rateLimiter: RefreshRateLimiter

    private val stub: OperatorStubServer get() = OperatorStubServer.shared

    @BeforeEach
    fun resetState() {
        insertCustomer(id = "roman", name = "Роман", initials = "Р")
        insertCustomer(id = "alice", name = "Алиса", initials = "А")
        rateLimiter.clear()
    }

    @Test
    fun `проверить сейчас зачисляет по данным оператора и пишет запуск MANUAL`() {
        val topupId = createTopup(amountMinor = 5000)
        stub.markSucceeded(topupId)

        val result = postRefresh(topupId, customerId = "roman")
        assertThat(result.response.status).isEqualTo(200)

        val topup = topupState(topupId)
        assertThat(topup.status).isEqualTo("CREDITED")
        assertThat(topup.source).isEqualTo("RECONCILIATION")
        val runId = requireNotNull(topup.reconciliationRunId)
        val node = JSON.readTree(result.response.contentAsString)
        assertThat(node.get("status").asString()).isEqualTo("CREDITED")
        assertThat(node.get("source").asString()).isEqualTo("RECONCILIATION")
        assertThat(node.get("reconciliation_run_id").asString()).isEqualTo(runId.toString())

        val run = runState(runId)
        assertThat(run.trigger).isEqualTo("MANUAL")
        assertThat(run.status).isEqualTo("DONE")
        assertThat(run.scanned).isEqualTo(1)
        assertThat(run.credited).isEqualTo(1)
        assertThat(run.startedAt).isNotNull()
        assertThat(run.finishedAt).isNotNull()
        assertThat(run.error).isNull()
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(stub.lookupCalls).containsExactly(topupId)
        assertBalanceInvariant()
    }

    @Test
    fun `проверить сейчас не истекает свежее PENDING у оператора — покупатель ещё может оплатить`() {
        val topupId = createTopup(amountMinor = 5000)

        val result = postRefresh(topupId, customerId = "roman")
        assertThat(result.response.status).isEqualTo(200)
        val node = JSON.readTree(result.response.contentAsString)
        assertThat(node.get("status").asString()).isEqualTo("PROCESSING")
        assertThat(node.get("failure_reason").isNull).isTrue()

        val topup = topupState(topupId)
        assertThat(topup.status).isEqualTo("PROCESSING")
        assertThat(topup.source).isNull()
        assertThat(stub.lookupCalls).containsExactly(topupId)
        val runId = jdbc.sql("SELECT id FROM reconciliation_runs")
            .query(Long::class.java)
            .single()
        val run = runState(runId)
        assertThat(run.trigger).isEqualTo("MANUAL")
        assertThat(run.status).isEqualTo("DONE")
        assertThat(run.scanned).isEqualTo(1)
        assertThat(run.credited).isEqualTo(0)
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `проверить сейчас уважает лимит один раз в две секунды`() {
        val topupId = createTopup(amountMinor = 4000)
        stub.markAuthorized(topupId)

        val first = postRefresh(topupId, customerId = "roman")
        assertThat(first.response.status).isEqualTo(200)
        val firstNode = JSON.readTree(first.response.contentAsString)
        assertThat(firstNode.get("status").asString()).isEqualTo("PROCESSING")
        assertThat(firstNode.get("paid_at").isNull).isFalse()

        val second = postRefresh(topupId, customerId = "roman")
        assertThat(second.response.status).isEqualTo(200)
        assertThat(JSON.readTree(second.response.contentAsString).get("status").asString()).isEqualTo("PROCESSING")
        assertThat(stub.lookupCalls).containsExactly(topupId)
        assertThat(count("reconciliation_runs")).isEqualTo(1)
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `проверить сейчас возвращает 404 для чужого и неизвестного пополнения`() {
        val topupId = createTopup(amountMinor = 5000)

        val foreign = postRefresh(topupId, customerId = "alice")
        assertThat(foreign.response.status).isEqualTo(404)
        assertThat(JSON.readTree(foreign.response.contentAsString).get("code").asString())
            .isEqualTo("TOPUP_NOT_FOUND")

        val missing = postRefresh("999999", customerId = "roman")
        assertThat(missing.response.status).isEqualTo(404)
        assertThat(JSON.readTree(missing.response.contentAsString).get("code").asString())
            .isEqualTo("TOPUP_NOT_FOUND")

        val noHeader = mockMvc.post("/api/topups/$topupId/refresh").andReturn()
        assertThat(noHeader.response.status).isEqualTo(400)
        assertThat(JSON.readTree(noHeader.response.contentAsString).get("code").asString())
            .isEqualTo("CUSTOMER_HEADER_REQUIRED")
        assertThat(stub.lookupCalls).isEmpty()
        assertThat(count("reconciliation_runs")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `проверить сейчас при недоступном операторе — 503 и запись MANUAL с ошибкой`() {
        val topupId = createTopup(amountMinor = 5000)
        stub.available = false

        val result = postRefresh(topupId, customerId = "roman")
        assertThat(result.response.status).isEqualTo(503)
        assertThat(JSON.readTree(result.response.contentAsString).get("code").asString())
            .isEqualTo("OPERATOR_UNAVAILABLE")

        val runId = jdbc.sql("SELECT id FROM reconciliation_runs")
            .query(Long::class.java)
            .single()
        val run = runState(runId)
        assertThat(run.trigger).isEqualTo("MANUAL")
        assertThat(run.status).isEqualTo("ERROR")
        assertThat(run.error).isEqualTo("оператор недоступен")
        assertThat(run.finishedAt).isNotNull()
        assertThat(topupState(topupId).status).isEqualTo("PROCESSING")
        assertThat(balanceOf("roman")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `проверить сейчас зачисляет поздний успех после «Не прошло»`() {
        val topupId = createTopup(amountMinor = 5000)
        jdbc.sql(
            """
            UPDATE topups
               SET status = 'FAILED', failure_reason = 'DECLINED', failed_at = now()
             WHERE id = :id
            """.trimIndent(),
        )
            .param("id", topupId.toLong())
            .update()
        stub.markSucceeded(topupId)

        val result = postRefresh(topupId, customerId = "roman")
        assertThat(result.response.status).isEqualTo(200)
        val node = JSON.readTree(result.response.contentAsString)
        assertThat(node.get("status").asString()).isEqualTo("CREDITED")
        assertThat(node.get("source").asString()).isEqualTo("RECONCILIATION")
        assertThat(node.get("failure_reason").isNull).isTrue()
        val topup = topupState(topupId)
        assertThat(topup.reconciliationRunId).isNotNull()
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(runState(requireNotNull(topup.reconciliationRunId)).status).isEqualTo("DONE")
        assertBalanceInvariant()
    }

    private fun postRefresh(topupId: String, customerId: String): MvcResult =
        mockMvc.post("/api/topups/$topupId/refresh") {
            header("X-Customer-Id", customerId)
        }.andReturn()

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

    private fun topupState(topupId: String): TopupState = jdbc.sql(
        "SELECT status, source, reconciliation_run_id FROM topups WHERE id = :id",
    )
        .param("id", topupId.toLong())
        .query { rs, _ ->
            TopupState(
                status = rs.getString("status"),
                source = rs.getString("source"),
                reconciliationRunId = rs.getObject("reconciliation_run_id")?.let { (it as Number).toLong() },
            )
        }
        .single()

    private fun runState(runId: Long): RunState = jdbc.sql(
        "SELECT trigger_type, status, scanned, credited, started_at, finished_at, error " +
            "FROM reconciliation_runs WHERE id = :id",
    )
        .param("id", runId)
        .query { rs, _ ->
            RunState(
                trigger = rs.getString("trigger_type"),
                status = rs.getString("status"),
                scanned = rs.getInt("scanned"),
                credited = rs.getInt("credited"),
                startedAt = rs.getObject("started_at"),
                finishedAt = rs.getObject("finished_at"),
                error = rs.getString("error"),
            )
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
        val reconciliationRunId: Long?,
    )

    private data class RunState(
        val trigger: String,
        val status: String,
        val scanned: Int,
        val credited: Int,
        val startedAt: Any?,
        val finishedAt: Any?,
        val error: String?,
    )

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
