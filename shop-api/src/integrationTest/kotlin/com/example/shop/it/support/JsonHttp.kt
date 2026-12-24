package com.example.shop.it.support

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import tools.jackson.databind.JsonNode

/** Ответ настоящего HTTP-вызова сервиса: статус, заголовки, тело. */
internal data class HttpResult(
    val status: Int,
    val headers: Map<String, List<String>>,
    val body: String,
) {
    /** Значение заголовка без учёта регистра имени. */
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun json(): JsonNode = JSON.readTree(body)
}

/**
 * Тонкий HTTP-клиент интеграционных тестов на JDK HttpClient: настоящие запросы
 * к поднятым в JVM приложениям, любой статус возвращается значением без исключений.
 */
internal class JsonHttp(private val baseUrl: String) {

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    fun get(path: String, headers: Map<String, String> = emptyMap()): HttpResult =
        send("GET", path, body = null, headers = headers)

    fun post(path: String, body: String? = null, headers: Map<String, String> = emptyMap()): HttpResult =
        send("POST", path, body, headers)

    fun put(path: String, body: String? = null, headers: Map<String, String> = emptyMap()): HttpResult =
        send("PUT", path, body, headers)

    private fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
        val builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(15))
        headers.forEach { (name, value) -> builder.header(name, value) }
        if (body != null) {
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                builder.header("Content-Type", "application/json")
            }
            builder.method(method, HttpRequest.BodyPublishers.ofString(body))
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        return HttpResult(
            status = response.statusCode(),
            headers = response.headers().map(),
            body = response.body().orEmpty(),
        )
    }
}

/** Кодирование сегмента пути запроса. */
internal fun pathSegment(raw: String): String = URLEncoder.encode(raw, StandardCharsets.UTF_8)
