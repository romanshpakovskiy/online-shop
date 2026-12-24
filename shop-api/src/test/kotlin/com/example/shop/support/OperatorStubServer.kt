package com.example.shop.support

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.Volatile

/**
 * Локальный stub HTTP-оператора для тестов shop-api: повторяет контракт мока
 * (`POST /operator/payments`, `POST /operator/payments/{ref}/confirm`,
 * `GET /operator/operations`, `GET /operator/operations/by-reference/{ref}`) без сети
 * и позволяет включать недоступность, отказ подтверждения и менять статусы операций.
 */
class OperatorStubServer : AutoCloseable {

    /** Захваченный вызов регистрации платежа. */
    data class RegisterCall(val reference: String, val amountMinor: Long, val method: String)

    /** Режим подтверждения у stub-оператора. */
    enum class ConfirmMode {
        OK,
        NOT_FOUND,
        PAYMENT_FAILED,
    }

    /** Операция stub-оператора: ссылка магазина, статус и времена для списка и поиска. */
    data class StubOperation(
        val operationId: String,
        val reference: String,
        val amountMinor: Long,
        val method: String,
        val seq: Long,
        val status: String,
        val createdAt: Instant,
        val authorizedAt: Instant?,
        val completedAt: Instant?,
        val updatedAt: Instant,
    )

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val lock = Any()
    private val operations = LinkedHashMap<String, StubOperation>()
    private var nextSeq = 0L
    private val registerCallsList = CopyOnWriteArrayList<RegisterCall>()
    private val confirmCallsList = CopyOnWriteArrayList<String>()
    private val lookupCallsList = CopyOnWriteArrayList<String>()
    private val listCallsList = CopyOnWriteArrayList<String>()

    /** false — все вызовы отвечают 503: проверка OPERATOR_UNAVAILABLE. */
    @Volatile
    var available: Boolean = true

    /** Поведение подтверждения, когда оператор доступен. */
    @Volatile
    var confirmMode: ConfirmMode = ConfirmMode.OK

    val port: Int get() = server.address.port
    val baseUrl: String get() = "http://127.0.0.1:$port"
    val registerCalls: List<RegisterCall> get() = registerCallsList.toList()
    val confirmCalls: List<String> get() = confirmCallsList.toList()
    val lookupCalls: List<String> get() = lookupCallsList.toList()
    val listCalls: List<String> get() = listCallsList.toList()

    /** Идентификатор операции, выданный при регистрации ссылки, если она была. */
    fun operationIdFor(reference: String): String? = synchronized(lock) { operations[reference]?.operationId }

    /** Состояние операции stub-оператора по ссылке — для подготовки сценариев сверки. */
    fun operationFor(reference: String): StubOperation? = synchronized(lock) { operations[reference] }

    /** Переводит операцию в SUCCESS и запоминает время завершения. */
    fun markSucceeded(reference: String, at: Instant = nowMicros()) =
        setStatus(reference, status = "SUCCESS", at = at, completedAt = at)

    /** Переводит операцию в FAILED и запоминает время завершения. */
    fun markFailed(reference: String, at: Instant = nowMicros()) =
        setStatus(reference, status = "FAILED", at = at, completedAt = at)

    /** Переводит операцию в AUTHORIZED: время оплаты и время изменения. */
    fun markAuthorized(reference: String, at: Instant = nowMicros()) =
        setStatus(reference, status = "AUTHORIZED", at = at, authorizedAt = at)

    /** Меняет время изменения операции — для проверки окна водяного знака. */
    fun touchOperation(reference: String, updatedAt: Instant) {
        synchronized(lock) {
            val existing = operations[reference] ?: return
            operations[reference] = existing.copy(updatedAt = updatedAt)
        }
    }

    /** Изоляция между тестами: доступность, режимы, вызовы и операции. */
    fun reset() {
        synchronized(lock) {
            available = true
            confirmMode = ConfirmMode.OK
            operations.clear()
            nextSeq = 0
            registerCallsList.clear()
            confirmCallsList.clear()
            lookupCallsList.clear()
            listCallsList.clear()
        }
    }

    init {
        server.createContext("/") { exchange: HttpExchange ->
            try {
                handle(exchange)
            } finally {
                exchange.close()
            }
        }
        server.executor = Executors.newFixedThreadPool(STUB_THREADS) { runnable ->
            Thread(runnable, "operator-stub").apply { isDaemon = true }
        }
        server.start()
    }

    override fun close() {
        server.stop(0)
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        if (!available) {
            respond(exchange, 503, """{"code":"UNAVAILABLE","message":"operator unavailable"}""")
            return
        }
        when {
            path == "/operator/payments" -> handleRegister(exchange, body)
            CONFIRM_PATH.matches(path) -> {
                val reference = path.removePrefix("/operator/payments/").removeSuffix("/confirm")
                handleConfirm(exchange, reference)
            }
            path == "/operator/operations" -> handleListOperations(exchange)
            BY_REFERENCE_PATH.matches(path) -> {
                val reference = URLDecoder.decode(
                    path.removePrefix("/operator/operations/by-reference/"),
                    StandardCharsets.UTF_8,
                )
                handleByReference(exchange, reference)
            }
            else -> respond(exchange, 404, """{"code":"NOT_FOUND","message":"unknown path"}""")
        }
    }

    private fun handleRegister(exchange: HttpExchange, body: String) {
        val node = JSON.readTree(body)
        val reference = node.get("reference").asString()
        val amountMinor = node.get("amount_minor").asLong()
        val method = node.get("method").asString()
        registerCallsList.add(RegisterCall(reference, amountMinor, method))
        val (operation, created) = synchronized(lock) {
            val existing = operations[reference]
            if (existing != null) {
                existing to false
            } else {
                val now = nowMicros()
                val fresh = StubOperation(
                    operationId = UUID.randomUUID().toString(),
                    reference = reference,
                    amountMinor = amountMinor,
                    method = method,
                    seq = ++nextSeq,
                    status = "PENDING",
                    createdAt = now,
                    authorizedAt = null,
                    completedAt = null,
                    updatedAt = now,
                )
                operations[reference] = fresh
                fresh to true
            }
        }
        val status = if (created) 201 else 200
        respond(exchange, status, resourceJson(operation))
    }

    private fun handleConfirm(exchange: HttpExchange, reference: String) {
        confirmCallsList.add(reference)
        val operation = synchronized(lock) {
            val existing = operations[reference] ?: return@synchronized null
            if (confirmMode == ConfirmMode.OK) {
                val now = nowMicros()
                val updated = existing.copy(
                    status = "AUTHORIZED",
                    authorizedAt = existing.authorizedAt ?: now,
                    updatedAt = now,
                )
                operations[reference] = updated
                updated
            } else {
                existing
            }
        }
        when {
            confirmMode == ConfirmMode.NOT_FOUND || operation == null ->
                respond(exchange, 404, """{"code":"OPERATION_NOT_FOUND","message":"not found"}""")
            confirmMode == ConfirmMode.PAYMENT_FAILED ->
                respond(exchange, 409, """{"code":"PAYMENT_FAILED","message":"payment failed"}""")
            else -> respond(exchange, 200, resourceJson(operation))
        }
    }

    private fun handleListOperations(exchange: HttpExchange) {
        listCallsList.add(exchange.requestURI.rawQuery.orEmpty())
        val query = parseQuery(exchange.requestURI.rawQuery)
        val updatedSince = query["updated_since"]?.let(::parseInstant)
        if (query["updated_since"] != null && updatedSince == null) {
            respond(exchange, 400, """{"code":"INVALID_REQUEST","message":"updated_since"}""")
            return
        }
        val limit = (query["limit"]?.toIntOrNull() ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val cursor = query["cursor"]?.let(::parseCursor)
        val since = updatedSince ?: Instant.EPOCH
        val matched = synchronized(lock) {
            operations.values
                .filter { it.updatedAt >= since }
                .filter { op -> cursor == null || isAfterCursor(op, cursor) }
                .sortedWith(compareBy<StubOperation> { it.updatedAt }.thenBy { it.seq })
        }
        val page = matched.take(limit)
        val hasNext = matched.size > limit
        val nextCursor = if (hasNext && page.isNotEmpty()) {
            page.last().let { "${it.updatedAt}|${it.seq}" }
        } else {
            null
        }
        val items = page.joinToString(separator = ",") { resourceJson(it) }
        val next = nextCursor?.let { "\"$it\"" } ?: "null"
        respond(exchange, 200, """{"items":[$items],"next_cursor":$next}""")
    }

    private fun handleByReference(exchange: HttpExchange, reference: String) {
        lookupCallsList.add(reference)
        val operation = synchronized(lock) { operations[reference] }
        if (operation == null) {
            respond(exchange, 404, """{"code":"OPERATION_NOT_FOUND","message":"not found"}""")
        } else {
            respond(exchange, 200, resourceJson(operation))
        }
    }

    private fun setStatus(
        reference: String,
        status: String,
        at: Instant,
        authorizedAt: Instant? = null,
        completedAt: Instant? = null,
    ) {
        synchronized(lock) {
            val existing = operations[reference] ?: return
            operations[reference] = existing.copy(
                status = status,
                authorizedAt = authorizedAt ?: existing.authorizedAt,
                completedAt = completedAt ?: existing.completedAt,
                updatedAt = at,
            )
        }
    }

    /**
     * Время оператора с точностью до микросекунд — как `timestamptz` PostgreSQL:
     * на Linux `Instant.now()` отдаёт наносекунды, и сравнение с водяным знаком из базы падало.
     */
    private fun nowMicros(): Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) {
            return emptyMap()
        }
        return rawQuery.split('&')
            .filter { it.isNotEmpty() }
            .associate { part ->
                val separator = part.indexOf('=')
                if (separator < 0) {
                    URLDecoder.decode(part, StandardCharsets.UTF_8) to ""
                } else {
                    val name = URLDecoder.decode(part.substring(0, separator), StandardCharsets.UTF_8)
                    val value = URLDecoder.decode(part.substring(separator + 1), StandardCharsets.UTF_8)
                    name to value
                }
            }
    }

    private fun parseInstant(raw: String): Instant? = try {
        Instant.parse(raw)
    } catch (exception: DateTimeParseException) {
        null
    }

    private fun parseCursor(raw: String): Cursor? {
        val separator = raw.lastIndexOf('|')
        val updatedAt = if (separator > 0) parseInstant(raw.substring(0, separator)) else null
        val seq = if (separator > 0) raw.substring(separator + 1).toLongOrNull() else null
        return if (updatedAt != null && seq != null) Cursor(updatedAt, seq) else null
    }

    private fun isAfterCursor(operation: StubOperation, cursor: Cursor): Boolean =
        operation.updatedAt > cursor.updatedAt ||
            (operation.updatedAt == cursor.updatedAt && operation.seq > cursor.seq)

    private fun resourceJson(operation: StubOperation): String {
        val authorized = operation.authorizedAt?.let { "\"$it\"" } ?: "null"
        val completed = operation.completedAt?.let { "\"$it\"" } ?: "null"
        return """{"operation_id":"${operation.operationId}","reference":"${operation.reference}",""" +
            """"amount_minor":${operation.amountMinor},"method":"${operation.method}",""" +
            """"status":"${operation.status}","seq":${operation.seq},""" +
            """"created_at":"${operation.createdAt}","authorized_at":$authorized,""" +
            """"completed_at":$completed,"updated_at":"${operation.updatedAt}"}"""
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    private data class Cursor(val updatedAt: Instant, val seq: Long)

    companion object {
        const val TEST_WEBHOOK_SECRET = "test-webhook-secret-t05"

        private const val STUB_THREADS = 8
        private const val DEFAULT_LIMIT = 100
        private const val MAX_LIMIT = 500
        private val CONFIRM_PATH = Regex("^/operator/payments/[^/]+/confirm$")
        private val BY_REFERENCE_PATH = Regex("^/operator/operations/by-reference/[^/]+$")
        private val JSON = tools.jackson.databind.json.JsonMapper.builder().build()

        /** Один stub на весь прогон тестов: адрес подставляется в контекст Spring. */
        val shared: OperatorStubServer by lazy { OperatorStubServer() }
    }
}
