package com.example.shop.support

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.Volatile

/**
 * Локальный stub HTTP-оператора для тестов shop-api: повторяет контракт мока
 * (`POST /operator/payments`, `POST /operator/payments/{ref}/confirm`) без сети
 * и позволяет включить недоступность и отказ подтверждения.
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

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val lock = Any()
    private val registered = ConcurrentHashMap<String, String>()
    private val registerCallsList = CopyOnWriteArrayList<RegisterCall>()
    private val confirmCallsList = CopyOnWriteArrayList<String>()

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

    /** Идентификатор операции, выданный при регистрации ссылки, если она была. */
    fun operationIdFor(reference: String): String? = registered[reference]

    /** Изоляция между тестами: доступность, режимы, вызовы и зарегистрированные ссылки. */
    fun reset() {
        synchronized(lock) {
            available = true
            confirmMode = ConfirmMode.OK
            registered.clear()
            registerCallsList.clear()
            confirmCallsList.clear()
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
            else -> respond(exchange, 404, """{"code":"NOT_FOUND","message":"unknown path"}""")
        }
    }

    private fun handleRegister(exchange: HttpExchange, body: String) {
        val node = JSON.readTree(body)
        val reference = node.get("reference").asString()
        val amountMinor = node.get("amount_minor").asLong()
        val method = node.get("method").asString()
        registerCallsList.add(RegisterCall(reference, amountMinor, method))
        val (operationId, created) = synchronized(lock) {
            val existing = registered[reference]
            if (existing != null) {
                existing to false
            } else {
                val fresh = UUID.randomUUID().toString()
                registered[reference] = fresh
                fresh to true
            }
        }
        val status = if (created) 201 else 200
        respond(exchange, status, operationJson(operationId, reference, "PENDING", authorizedAt = null))
    }

    private fun handleConfirm(exchange: HttpExchange, reference: String) {
        confirmCallsList.add(reference)
        val operationId = registered[reference]
        when {
            confirmMode == ConfirmMode.NOT_FOUND || operationId == null ->
                respond(exchange, 404, """{"code":"OPERATION_NOT_FOUND","message":"not found"}""")
            confirmMode == ConfirmMode.PAYMENT_FAILED ->
                respond(exchange, 409, """{"code":"PAYMENT_FAILED","message":"payment failed"}""")
            else -> respond(
                exchange,
                200,
                operationJson(operationId, reference, "AUTHORIZED", authorizedAt = Instant.now()),
            )
        }
    }

    private fun operationJson(
        operationId: String,
        reference: String,
        status: String,
        authorizedAt: Instant?,
    ): String {
        val authorized = authorizedAt?.let { "\"$it\"" } ?: "null"
        return """{"operation_id":"$operationId","reference":"$reference",""" +
            """"status":"$status","authorized_at":$authorized}"""
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    companion object {
        const val TEST_WEBHOOK_SECRET = "test-webhook-secret-t05"

        private const val STUB_THREADS = 8
        private val CONFIRM_PATH = Regex("^/operator/payments/[^/]+/confirm$")
        private val JSON = tools.jackson.databind.json.JsonMapper.builder().build()

        /** Один stub на весь прогон тестов: адрес подставляется в контекст Spring. */
        val shared: OperatorStubServer by lazy { OperatorStubServer() }
    }
}
