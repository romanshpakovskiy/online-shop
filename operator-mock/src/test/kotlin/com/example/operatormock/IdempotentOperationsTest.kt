package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.awaitUntil
import com.example.operatormock.support.moment
import com.example.operatormock.support.number
import com.example.operatormock.support.optionalText
import com.example.operatormock.support.text
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.http.HttpStatus

/** Идемпотентность регистрации и подтверждения, ошибки контракта (architecture.md, §6 и §9). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IdempotentOperationsTest {

    private lateinit var app: MockApp

    @BeforeAll
    fun startApp() {
        SharedPostgres.reset()
        app = MockApp.start(
            "operator.webhook.url" to "http://127.0.0.1:1/unreachable",
            "operator.payments.confirm-delay" to "300ms",
            "operator.scanner.interval" to "25ms",
        )
    }

    @AfterAll
    fun stopApp() {
        app.close()
    }

    @BeforeEach
    fun resetDatabase() {
        SharedPostgres.reset()
    }

    @AfterEach
    fun assertInvariants() {
        TestDb.assertDeliveryInvariants()
    }

    @Test
    fun `регистрация с той же ссылкой идемпотентна`() {
        val reference = "idem-reg-${UUID.randomUUID()}"
        val first = app.api.register(reference, amountMinor = 1200, method = "CARD")
        val second = app.api.register(reference, amountMinor = 9999, method = "CARD")

        assertEquals(HttpStatus.CREATED, first.statusCode, "первая регистрация создаёт операцию")
        assertEquals(HttpStatus.OK, second.statusCode, "повтор с той же ссылкой возвращает операцию")
        assertEquals(
            first.body?.text("operation_id"),
            second.body?.text("operation_id"),
            "повтор возвращает ту же операцию",
        )
        assertEquals(
            1200,
            second.body?.number("amount_minor"),
            "повтор не меняет сумму исходной операции",
        )
        assertEquals(
            first.body?.text("created_at"),
            second.body?.text("created_at"),
            "время создания исходной операции сохраняется",
        )
        assertEquals(1, TestDb.paymentCount(), "в базе ровно одна операция")
    }

    @Test
    fun `подтверждение идемпотентно`() {
        val reference = "idem-confirm-${UUID.randomUUID()}"
        app.api.register(reference)
        val first = app.api.confirm(reference)
        val second = app.api.confirm(reference)

        assertEquals(HttpStatus.OK, first.statusCode)
        assertEquals(HttpStatus.OK, second.statusCode, "повторное подтверждение не ошибка")
        assertEquals("AUTHORIZED", second.body?.text("status"))
        assertEquals(
            first.body?.text("authorized_at"),
            second.body?.text("authorized_at"),
            "время оплаты не меняется при повторе",
        )

        val completed = awaitUntil("платёж доведён до SUCCESS") {
            app.api.byReference(reference).body?.takeIf { it.text("status") == "SUCCESS" }
        }
        val third = app.api.confirm(reference)
        assertEquals(HttpStatus.OK, third.statusCode, "подтверждение завершённого платежа возвращает состояние")
        assertEquals("SUCCESS", third.body?.text("status"))
        assertEquals(completed.text("completed_at"), third.body?.optionalText("completed_at"))
        assertNotNull(completed.moment("completed_at"))
    }

    @Test
    fun `подтверждение отклонённого платежа возвращает PAYMENT_FAILED`() {
        val reference = "idem-failed-${UUID.randomUUID()}"
        app.api.register(reference)
        TestDb.execute(
            """
            UPDATE payments SET status = 'FAILED', completed_at = now(), updated_at = now()
             WHERE merchant_reference = ?
            """.trimIndent(),
            listOf(reference),
        )

        val response = app.api.confirm(reference)
        assertEquals(HttpStatus.CONFLICT, response.statusCode)
        assertEquals("PAYMENT_FAILED", response.body?.text("code"))
    }

    @Test
    fun `подтверждение неизвестной ссылки возвращает OPERATION_NOT_FOUND`() {
        val response = app.api.confirm("no-such-${UUID.randomUUID()}")
        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
        assertEquals("OPERATION_NOT_FOUND", response.body?.text("code"))
    }

    @Test
    fun `некорректная регистрация отклоняется со стабильным кодом`() {
        val badAmount = app.api.register("bad-amount-${UUID.randomUUID()}", amountMinor = 0)
        assertEquals(HttpStatus.BAD_REQUEST, badAmount.statusCode)
        assertEquals("INVALID_REQUEST", badAmount.body?.text("code"))
        assertEquals(0, TestDb.paymentCount(), "некорректная регистрация не создаёт операцию")

        val missingReference = app.api.registerRaw(mapOf("amount_minor" to 100, "method" to "CARD"))
        assertEquals(HttpStatus.BAD_REQUEST, missingReference.statusCode)
        assertEquals("INVALID_REQUEST", missingReference.body?.text("code"))
        assertEquals(0, TestDb.paymentCount())
    }
}
