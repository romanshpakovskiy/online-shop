package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.WebhookStubServer
import com.example.operatormock.support.awaitUntil
import com.example.operatormock.support.moment
import com.example.operatormock.support.optionalText
import com.example.operatormock.support.text
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

/**
 * Жизненный цикл ведётся по базе: подтверждение с долгой задержкой, контекст
 * закрывается до срабатывания сканера, новый контекст на той же базе доводит
 * платёж до SUCCESS (architecture.md, §9; ADR-0005).
 */
class LifecycleRestartTest {

    @Test
    fun `жизненный цикл переживает перезапуск контекста`() {
        SharedPostgres.reset()
        val stub = WebhookStubServer()
        val reference = "restart-${UUID.randomUUID()}"

        // Первый контекст: срок доведения 2 секунды, сканер почти не тикает —
        // он не успеет сработать до закрытия контекста.
        val first = MockApp.start(
            "operator.webhook.url" to stub.url,
            "operator.payments.confirm-delay" to "2s",
            "operator.scanner.interval" to "60s",
        )
        first.api.register(reference)
        first.api.confirm(reference)
        assertEquals(HttpStatus.OK, first.api.byReference(reference).statusCode)
        val beforeRestart = first.api.byReference(reference).body!!
        assertEquals("AUTHORIZED", beforeRestart.text("status"))
        first.close()

        // Новый контекст на той же базе: сканер тикает часто и доводит платёж
        // по confirm_due_at, записанному первым контекстом.
        val second = MockApp.start(
            "operator.webhook.url" to stub.url,
            "operator.payments.confirm-delay" to "2s",
            "operator.scanner.interval" to "25ms",
        )
        try {
            val after = awaitUntil("платёж доведён до SUCCESS новым контекстом") {
                second.api.byReference(reference).body?.takeIf { it.text("status") == "SUCCESS" }
            }
            assertEquals(beforeRestart.text("authorized_at"), after.optionalText("authorized_at"))
            assertEquals(beforeRestart.text("operation_id"), after.text("operation_id"), "операция та же")
            val awaiting = Duration.between(after.moment("authorized_at"), after.moment("completed_at"))
            assertTrue(awaiting.toMillis() in 1_500..10_000, "сканер дождался confirm_due_at (около 2 с): $awaiting")
        } finally {
            second.close()
            stub.close()
        }
        TestDb.assertDeliveryInvariants()
    }
}
