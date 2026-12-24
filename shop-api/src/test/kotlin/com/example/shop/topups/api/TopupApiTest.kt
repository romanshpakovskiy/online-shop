package com.example.shop.topups.api

import com.example.shop.support.IntegrationTestBase
import com.example.shop.support.OperatorStubServer
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper

/** POST /api/topups, confirm и GET /api/topups/{id}: контракт, идемпотентность, ETag. */
internal class TopupApiTest : IntegrationTestBase() {

    private val stub: OperatorStubServer get() = OperatorStubServer.shared

    @BeforeEach
    fun createCustomer() {
        insertCustomer(id = "roman", name = "Роман", initials = "Р")
    }

    @Test
    fun `AC-01 — повтор ключа не создаёт второе пополнение`() {
        val key = "key-${UUID.randomUUID()}"
        val first = postTopup(key = key, amountMinor = 5000, method = "APPLE_PAY")
        assertThat(first.response.status).isEqualTo(201)

        val node = JSON.readTree(first.response.contentAsString)
        val topupId = node.get("id").asString()
        assertThat(node.properties().asSequence().map { it.key }.toSet())
            .containsExactlyInAnyOrder(
                "id", "customer_id", "amount_minor", "method", "status", "source",
                "failure_reason", "reconciliation_run_id", "created_at",
                "paid_at", "credited_at", "failed_at",
            )
        assertThat(node.get("customer_id").asString()).isEqualTo("roman")
        assertThat(node.get("amount_minor").asLong()).isEqualTo(5000)
        assertThat(node.get("method").asString()).isEqualTo("APPLE_PAY")
        assertThat(node.get("status").asString()).isEqualTo("PROCESSING")
        assertThat(node.get("source").isNull).isTrue()
        assertThat(node.get("failure_reason").isNull).isTrue()
        assertThat(node.get("reconciliation_run_id").isNull).isTrue()
        assertThat(node.get("paid_at").isNull).isTrue()
        assertThat(node.get("credited_at").isNull).isTrue()
        assertThat(node.get("failed_at").isNull).isTrue()
        assertThat(node.get("created_at").asString()).isNotBlank()

        val second = postTopup(key = key, amountMinor = 5000, method = "APPLE_PAY")
        assertThat(second.response.status).isEqualTo(200)
        assertThat(JSON.readTree(second.response.contentAsString).get("id").asString()).isEqualTo(topupId)

        assertThat(count("topups")).isEqualTo(1)
        assertThat(stub.registerCalls).hasSize(1)
        val call = stub.registerCalls.single()
        assertThat(call.reference).isEqualTo(topupId)
        assertThat(call.amountMinor).isEqualTo(5000)
        assertThat(call.method).isEqualTo("APPLE_PAY")
        assertBalanceInvariant()
    }

    @Test
    fun `повтор ключа с другими параметрами — 409 IDEMPOTENCY_KEY_REUSED`() {
        val key = "key-${UUID.randomUUID()}"
        assertThat(postTopup(key = key, amountMinor = 5000, method = "CARD").response.status).isEqualTo(201)

        val conflict = postTopup(key = key, amountMinor = 6000, method = "CARD")
        assertThat(conflict.response.status).isEqualTo(409)
        assertThat(JSON.readTree(conflict.response.contentAsString).get("code").asString())
            .isEqualTo("IDEMPOTENCY_KEY_REUSED")
        assertThat(count("topups")).isEqualTo(1)
        assertBalanceInvariant()
    }

    @Test
    fun `сумма вне диапазона — 422 AMOUNT_OUT_OF_RANGE с границами`() {
        val tooSmall = postTopup(key = "small", amountMinor = 499)
        assertThat(tooSmall.response.status).isEqualTo(422)
        val smallNode = JSON.readTree(tooSmall.response.contentAsString)
        assertThat(smallNode.get("code").asString()).isEqualTo("AMOUNT_OUT_OF_RANGE")
        assertThat(smallNode.get("details").get("amount_minor").asLong()).isEqualTo(499)
        assertThat(smallNode.get("details").get("min_minor").asLong()).isEqualTo(500)
        assertThat(smallNode.get("details").get("max_minor").asLong()).isEqualTo(200_000)

        val tooBig = postTopup(key = "big", amountMinor = 200_001)
        assertThat(tooBig.response.status).isEqualTo(422)
        assertThat(JSON.readTree(tooBig.response.contentAsString).get("code").asString())
            .isEqualTo("AMOUNT_OUT_OF_RANGE")

        assertThat(count("topups")).isEqualTo(0)
        assertThat(stub.registerCalls).isEmpty()
        assertBalanceInvariant()
    }

    @Test
    fun `границы суммы 500 и 200000 допустимы`() {
        assertThat(postTopup(key = "min", amountMinor = 500).response.status).isEqualTo(201)
        assertThat(postTopup(key = "max", amountMinor = 200_000).response.status).isEqualTo(201)
        assertThat(count("topups")).isEqualTo(2)
        assertBalanceInvariant()
    }

    @Test
    fun `нечитаемое тело запроса — 400 INVALID_REQUEST, а не 500`() {
        val malformed = mockMvc.post("/api/topups") {
            header("X-Customer-Id", "roman")
            header("Idempotency-Key", "malformed-key")
            contentType = MediaType.APPLICATION_JSON
            content = "{not-json"
        }.andReturn()
        assertThat(malformed.response.status).isEqualTo(400)
        assertThat(JSON.readTree(malformed.response.contentAsString).get("code").asString())
            .isEqualTo("INVALID_REQUEST")
        assertThat(count("topups")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `неверный способ оплаты — 400 INVALID_METHOD, без ключа — 400 IDEMPOTENCY_KEY_REQUIRED`() {
        val invalidMethod = postTopup(key = "k", amountMinor = 5000, method = "CRYPTO")
        assertThat(invalidMethod.response.status).isEqualTo(400)
        val node = JSON.readTree(invalidMethod.response.contentAsString)
        assertThat(node.get("code").asString()).isEqualTo("INVALID_METHOD")
        assertThat(node.get("details").get("method").asString()).isEqualTo("CRYPTO")

        val noKey = mockMvc.post("/api/topups") {
            header("X-Customer-Id", "roman")
            contentType = MediaType.APPLICATION_JSON
            content = """{"amount_minor":5000,"method":"CARD"}"""
        }.andReturn()
        assertThat(noKey.response.status).isEqualTo(400)
        assertThat(JSON.readTree(noKey.response.contentAsString).get("code").asString())
            .isEqualTo("IDEMPOTENCY_KEY_REQUIRED")
        assertThat(count("topups")).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    fun `неизвестный покупатель — 404 CUSTOMER_NOT_FOUND, без заголовка — 400`() {
        val unknown = postTopup(customerId = "nobody", key = "k", amountMinor = 5000)
        assertThat(unknown.response.status).isEqualTo(404)
        assertThat(JSON.readTree(unknown.response.contentAsString).get("code").asString())
            .isEqualTo("CUSTOMER_NOT_FOUND")

        val noHeader = mockMvc.post("/api/topups") {
            header("Idempotency-Key", "k")
            contentType = MediaType.APPLICATION_JSON
            content = """{"amount_minor":5000,"method":"CARD"}"""
        }.andReturn()
        assertThat(noHeader.response.status).isEqualTo(400)
        assertThat(JSON.readTree(noHeader.response.contentAsString).get("code").asString())
            .isEqualTo("CUSTOMER_HEADER_REQUIRED")
        assertBalanceInvariant()
    }

    @Test
    fun `оператор недоступен при создании — 503 OPERATOR_UNAVAILABLE, повтор безопасен`() {
        val key = "key-${UUID.randomUUID()}"
        stub.available = false
        val failed = postTopup(key = key, amountMinor = 5000)
        assertThat(failed.response.status).isEqualTo(503)
        assertThat(JSON.readTree(failed.response.contentAsString).get("code").asString())
            .isEqualTo("OPERATOR_UNAVAILABLE")

        // Запись создана до вызова оператора и ждёт повторной регистрации.
        val persisted = jdbc.sql("SELECT status, operator_operation_id FROM topups")
            .query { rs, _ -> rs.getString("status") to rs.getString("operator_operation_id") }
            .single()
        assertThat(persisted.first).isEqualTo("PROCESSING")
        assertThat(persisted.second).isNull()
        assertThat(count("topups")).isEqualTo(1)

        stub.available = true
        val retried = postTopup(key = key, amountMinor = 5000)
        assertThat(retried.response.status).isEqualTo(200)
        assertThat(count("topups")).isEqualTo(1)
        val operationId = jdbc.sql("SELECT operator_operation_id FROM topups")
            .query(String::class.java)
            .single()
        assertThat(operationId).isNotBlank()
        assertBalanceInvariant()
    }

    @Test
    fun `подтверждение записывает paid_at и идемпотентно при повторе`() {
        val created = postTopup(key = "k", amountMinor = 5000)
        val id = JSON.readTree(created.response.contentAsString).get("id").asString()

        val confirmed = mockMvc.post("/api/topups/$id/confirm") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(confirmed.response.status).isEqualTo(200)
        val node = JSON.readTree(confirmed.response.contentAsString)
        assertThat(node.get("status").asString()).isEqualTo("PROCESSING")
        val paidAt = node.get("paid_at").asString()
        assertThat(paidAt).isNotBlank()

        val repeated = mockMvc.post("/api/topups/$id/confirm") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(repeated.response.status).isEqualTo(200)
        assertThat(JSON.readTree(repeated.response.contentAsString).get("paid_at").asString()).isEqualTo(paidAt)
        assertThat(stub.confirmCalls).containsExactly(id, id)
        assertBalanceInvariant()
    }

    @Test
    fun `подтверждение завершённого пополнения — 409`() {
        val creditedId = insertTopup("roman", "k1", 5000, "CREDITED")
        val credited = mockMvc.post("/api/topups/$creditedId/confirm") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(credited.response.status).isEqualTo(409)
        val creditedNode = JSON.readTree(credited.response.contentAsString)
        assertThat(creditedNode.get("code").asString()).isEqualTo("TOPUP_ALREADY_COMPLETED")
        assertThat(creditedNode.get("details").get("status").asString()).isEqualTo("CREDITED")

        val failedId = insertTopup("roman", "k2", 5000, "FAILED")
        val failed = mockMvc.post("/api/topups/$failedId/confirm") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(failed.response.status).isEqualTo(409)
        assertThat(JSON.readTree(failed.response.contentAsString).get("details").get("status").asString())
            .isEqualTo("FAILED")
        assertThat(stub.confirmCalls).isEmpty()
        assertBalanceInvariant()
    }

    @Test
    fun `подтверждение при недоступном операторе — 503, paid_at не ставится`() {
        val created = postTopup(key = "k", amountMinor = 5000)
        val id = JSON.readTree(created.response.contentAsString).get("id").asString()
        stub.available = false

        val failed = mockMvc.post("/api/topups/$id/confirm") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(failed.response.status).isEqualTo(503)
        assertThat(JSON.readTree(failed.response.contentAsString).get("code").asString())
            .isEqualTo("OPERATOR_UNAVAILABLE")
        val hasPaidAt = jdbc.sql("SELECT paid_at IS NOT NULL FROM topups WHERE id = :id")
            .param("id", id.toLong())
            .query(Boolean::class.java)
            .single()
        assertThat(hasPaidAt).isFalse()

        stub.available = true
        val retried = mockMvc.post("/api/topups/$id/confirm") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(retried.response.status).isEqualTo(200)
        assertThat(JSON.readTree(retried.response.contentAsString).get("paid_at").isNull).isFalse()
        assertBalanceInvariant()
    }

    @Test
    fun `GET пополнения отдаёт ETag, 304 по If-None-Match и 404 для неизвестного`() {
        insertCustomer(id = "alice", name = "Алиса", initials = "А")
        val created = postTopup(key = "k", amountMinor = 5000)
        val id = JSON.readTree(created.response.contentAsString).get("id").asString()

        val first = mockMvc.get("/api/topups/$id") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(first.response.status).isEqualTo(200)
        val etag = requireNotNull(first.response.getHeader("ETag"))
        assertThat(etag).startsWith("\"")

        val notModified = mockMvc.get("/api/topups/$id") {
            header("X-Customer-Id", "roman")
            header("If-None-Match", etag)
        }.andReturn()
        assertThat(notModified.response.status).isEqualTo(304)
        assertThat(notModified.response.contentAsString).isEmpty()

        // Статус изменился — ETag другой, старый If-None-Match больше не даёт 304.
        jdbc.sql(
            """
            UPDATE topups SET status = 'CREDITED', source = 'WEBHOOK', credited_at = now()
             WHERE id = :id
            """.trimIndent(),
        )
            .param("id", id.toLong())
            .update()
        val updated = mockMvc.get("/api/topups/$id") {
            header("X-Customer-Id", "roman")
            header("If-None-Match", etag)
        }.andReturn()
        assertThat(updated.response.status).isEqualTo(200)
        assertThat(requireNotNull(updated.response.getHeader("ETag"))).isNotEqualTo(etag)
        val node = JSON.readTree(updated.response.contentAsString)
        assertThat(node.get("status").asString()).isEqualTo("CREDITED")
        assertThat(node.get("source").asString()).isEqualTo("WEBHOOK")

        val missing = mockMvc.get("/api/topups/999999") {
            header("X-Customer-Id", "roman")
        }.andReturn()
        assertThat(missing.response.status).isEqualTo(404)
        val missingNode = JSON.readTree(missing.response.contentAsString)
        assertThat(missingNode.get("code").asString()).isEqualTo("TOPUP_NOT_FOUND")
        assertThat(missingNode.get("details").get("topup_id").asString()).isEqualTo("999999")

        val foreign = mockMvc.get("/api/topups/$id") {
            header("X-Customer-Id", "alice")
        }.andReturn()
        assertThat(foreign.response.status).isEqualTo(404)
        assertThat(JSON.readTree(foreign.response.contentAsString).get("code").asString())
            .isEqualTo("TOPUP_NOT_FOUND")
        assertBalanceInvariant()
    }

    private fun postTopup(
        customerId: String = "roman",
        key: String,
        amountMinor: Long,
        method: String = "CARD",
    ): MvcResult = mockMvc.post("/api/topups") {
        header("X-Customer-Id", customerId)
        header("Idempotency-Key", key)
        contentType = MediaType.APPLICATION_JSON
        content = """{"amount_minor":$amountMinor,"method":"$method"}"""
    }.andReturn()

    private fun count(table: String): Long =
        jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
