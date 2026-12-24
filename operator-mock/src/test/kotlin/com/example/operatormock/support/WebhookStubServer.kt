package com.example.operatormock.support

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.Volatile

/**
 * Локальный приёмник вебхуков на свободном порту: запоминает каждый запрос
 * и отвечает заданным статусом — для проверки диспетчера и подписи (T-03).
 */
class WebhookStubServer : AutoCloseable {

    /** Захваченный запрос: путь, заголовки (в нижнем регистре), тело и момент получения. */
    data class CapturedRequest(
        val path: String,
        val headers: Map<String, String>,
        val body: String,
        val receivedAt: Instant,
    )

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val captured = CopyOnWriteArrayList<CapturedRequest>()

    @Volatile
    var responseStatus: Int = 200

    val port: Int get() = server.address.port
    val url: String get() = "http://127.0.0.1:$port/webhooks"
    val requests: List<CapturedRequest> get() = captured.toList()

    /** Очищает память о запросах — изоляция между тестами. */
    fun reset() {
        captured.clear()
    }

    init {
        server.createContext("/") { exchange: HttpExchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val headers = exchange.requestHeaders.entries.associate { (key, values) ->
                key.lowercase() to (values.firstOrNull() ?: "")
            }
            captured.add(CapturedRequest(exchange.requestURI.path, headers, body, Instant.now()))
            exchange.sendResponseHeaders(responseStatus, -1)
            exchange.close()
        }
        server.executor = Executors.newFixedThreadPool(STUB_THREADS) { runnable ->
            Thread(runnable, "webhook-stub").apply { isDaemon = true }
        }
        server.start()
    }

    override fun close() {
        server.stop(0)
    }

    private companion object {
        const val STUB_THREADS = 8
    }
}
