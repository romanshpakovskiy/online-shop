package com.example.operatormock

import com.example.operatormock.support.MockApp
import com.example.operatormock.support.SharedPostgres
import com.example.operatormock.support.TestDb
import com.example.operatormock.support.awaitUntil
import com.example.operatormock.support.items
import com.example.operatormock.support.moment
import com.example.operatormock.support.number
import com.example.operatormock.support.optionalText
import com.example.operatormock.support.text
import java.time.Instant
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

/**
 * AC-05: сведения об операторе доступны отдельно от вебхуков, по API —
 * список за период со статусами и получение операции по идентификатору
 * и по ссылке на пополнение магазина.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OperationsApiTest {

    private lateinit var app: MockApp

    @BeforeAll
    fun startApp() {
        SharedPostgres.reset()
        app = MockApp.start(
            "operator.webhook.url" to "http://127.0.0.1:1/unreachable",
            "operator.payments.confirm-delay" to "200ms",
            "operator.scanner.interval" to "25ms",
            "operator.dispatcher.backoff-initial" to "60s",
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
    fun `AC-05 — операции доступны списком за период и по идентификатору и ссылке`() {
        val first = register("ac05-first", amountMinor = 500, method = "APPLE_PAY")
        val completed = register("ac05-second", amountMinor = 777, method = "CARD")
        val third = register("ac05-third", amountMinor = 900, method = "GOOGLE_PAY")

        app.api.confirm(completed)
        awaitUntil("платёж ac05-second доведён до SUCCESS") {
            app.api.byReference(completed).body?.takeIf { it.text("status") == "SUCCESS" }
        }

        val since = Instant.now().minusSeconds(60)
        val page = app.api.list(updatedSince = since.toString())
        assertEquals(HttpStatus.OK, page.statusCode)
        assertEquals(setOf("items", "next_cursor"), page.body?.keys)

        val items = page.body!!.items()
        assertEquals(3, items.size, "все три операции изменённые за период")

        // Порядок — по возрастанию (updated_at, seq).
        val pairs = items.map { it.moment("updated_at") to it.number("seq") }
        val expectedOrder = pairs.sortedWith(compareBy({ it.first }, { it.second }))
        assertEquals(expectedOrder, pairs, "порядок (updated_at, seq) возрастает")

        // Форма поля операции.
        val item = items.first()
        assertEquals(
            setOf(
                "operation_id", "reference", "amount_minor", "method", "status", "seq",
                "created_at", "authorized_at", "completed_at", "updated_at",
            ),
            item.keys,
        )
        assertTrue(item.text("operation_id").isNotEmpty(), "operation_id — строка")
        assertNotNull(item.moment("created_at"), "created_at — ISO-8601 момент")
        assertEquals("500", item.number("amount_minor").toString())

        val byReference = items.associateBy { it.text("reference") }
        assertEquals(500, byReference.getValue(first).number("amount_minor"))
        assertEquals("CARD", byReference.getValue(completed).text("method"))
        assertEquals("SUCCESS", byReference.getValue(completed).text("status"))
        assertEquals("PENDING", byReference.getValue(third).text("status"))
        assertNotNull(byReference.getValue(completed).optionalText("completed_at"), "у SUCCESS заполнено completed_at")
        assertEquals(null, byReference.getValue(first).optionalText("authorized_at"), "у PENDING нет authorized_at")

        // Поиск по идентификатору и по ссылке — тот же контракт.
        val operationId = byReference.getValue(completed).text("operation_id")
        assertEquals(byReference.getValue(completed), app.api.byId(operationId).body)
        assertEquals(byReference.getValue(first), app.api.byReference(first).body)

        // Неизвестная операция — 404 OPERATION_NOT_FOUND и по id, и по ссылке.
        val unknownId = app.api.byId(UUID.randomUUID().toString())
        assertEquals(HttpStatus.NOT_FOUND, unknownId.statusCode)
        assertEquals("OPERATION_NOT_FOUND", unknownId.body?.text("code"))
        val unknownReference = app.api.byReference("no-such-reference")
        assertEquals(HttpStatus.NOT_FOUND, unknownReference.statusCode)
        assertEquals("OPERATION_NOT_FOUND", unknownReference.body?.text("code"))

        // Фильтр по будущему моменту — пусто.
        val futurePage = app.api.list(updatedSince = Instant.now().plusSeconds(3600).toString())
        assertEquals(0, futurePage.body!!.items().size)
        assertEquals(null, futurePage.body?.optionalText("next_cursor"))
    }

    @Test
    fun `страница списка идёт по курсору без пропусков и повторов`() {
        val references = (1..5).map { index -> register("cursor-$index") }
        app.api.confirm(references.first())
        awaitUntil("первый платёж доведён до SUCCESS") {
            app.api.byReference(references.first()).body?.takeIf { it.text("status") == "SUCCESS" }
        }

        val expected = app.api.list().body!!.items().map { it.number("seq") }
        assertEquals(5, expected.size)

        val seen = mutableListOf<Long>()
        var cursor: String? = null
        while (true) {
            val page = app.api.list(limit = 2, cursor = cursor)
            val pageItems = page.body!!.items()
            seen.addAll(pageItems.map { it.number("seq") })
            cursor = page.body?.optionalText("next_cursor")
            if (cursor == null) {
                assertEquals(expected, seen, "курсор выдаёт все операции в порядке (updated_at, seq)")
                break
            }
            assertTrue(pageItems.isNotEmpty(), "курсор не зацикливается")
        }
        assertEquals(expected.size, seen.size, "ни одна операция не потеряна и не продублирована")
    }

    private fun register(reference: String, amountMinor: Long = 5000, method: String = "APPLE_PAY"): String {
        val uniqueReference = "$reference-${UUID.randomUUID()}"
        val response = app.api.register(uniqueReference, amountMinor, method)
        assertEquals(HttpStatus.CREATED, response.statusCode)
        return uniqueReference
    }
}
