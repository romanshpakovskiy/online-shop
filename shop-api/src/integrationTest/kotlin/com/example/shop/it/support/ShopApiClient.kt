package com.example.shop.it.support

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Клиент HTTP API магазина для интеграционных сценариев: только публичные
 * эндпоинты docs/architecture.md, §10 и приём вебхуков §7.
 */
internal class ShopApiClient(baseUrl: String) {

    private val http = JsonHttp(baseUrl)

    fun createTopup(
        customerId: String,
        idempotencyKey: String,
        amountMinor: Long,
        method: String = "CARD",
    ): HttpResult = http.post(
        path = "/api/topups",
        body = jsonBody("amount_minor" to amountMinor, "method" to method),
        headers = mapOf("X-Customer-Id" to customerId, "Idempotency-Key" to idempotencyKey),
    )

    fun confirmTopup(customerId: String, topupId: String): HttpResult = http.post(
        path = "/api/topups/${pathSegment(topupId)}/confirm",
        headers = mapOf("X-Customer-Id" to customerId),
    )

    fun getTopup(customerId: String, topupId: String, ifNoneMatch: String? = null): HttpResult {
        val headers = buildMap {
            put("X-Customer-Id", customerId)
            if (ifNoneMatch != null) {
                put("If-None-Match", ifNoneMatch)
            }
        }
        return http.get("/api/topups/${pathSegment(topupId)}", headers)
    }

    fun refreshTopup(customerId: String, topupId: String): HttpResult = http.post(
        path = "/api/topups/${pathSegment(topupId)}/refresh",
        headers = mapOf("X-Customer-Id" to customerId),
    )

    fun account(customerId: String): HttpResult = http.get(
        "/api/account",
        mapOf("X-Customer-Id" to customerId),
    )

    fun history(customerId: String, query: Map<String, String> = emptyMap()): HttpResult =
        http.get(
            path = "/api/history${queryString(query)}",
            headers = mapOf("X-Customer-Id" to customerId),
        )

    fun orders(customerId: String): HttpResult = http.get(
        "/api/orders",
        mapOf("X-Customer-Id" to customerId),
    )

    fun order(customerId: String, orderId: String): HttpResult = http.get(
        "/api/orders/${pathSegment(orderId)}",
        mapOf("X-Customer-Id" to customerId),
    )

    fun payOrder(customerId: String, orderId: String, idempotencyKey: String): HttpResult = http.post(
        path = "/api/orders/${pathSegment(orderId)}/payment",
        headers = mapOf("X-Customer-Id" to customerId, "Idempotency-Key" to idempotencyKey),
    )

    fun reconciliationRuns(limit: Int? = null): HttpResult {
        val query = if (limit != null) mapOf("limit" to limit.toString()) else emptyMap()
        return http.get("/api/reconciliation/runs${queryString(query)}")
    }

    fun restored(from: String? = null, to: String? = null): HttpResult {
        val query = buildMap {
            if (from != null) {
                put("from", from)
            }
            if (to != null) {
                put("to", to)
            }
        }
        return http.get("/api/reconciliation/restored${queryString(query)}")
    }

    fun sendWebhook(body: String, signature: String?): HttpResult {
        val headers = buildMap {
            if (signature != null) {
                put("X-Operator-Signature", signature)
            }
        }
        return http.post("/api/operator/webhooks", body = body, headers = headers)
    }

    fun prometheus(): HttpResult = http.get("/actuator/prometheus")

    private fun queryString(query: Map<String, String>): String {
        if (query.isEmpty()) {
            return ""
        }
        val encoded = query.entries.joinToString("&") { (name, value) ->
            "${URLEncoder.encode(name, StandardCharsets.UTF_8)}=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
        }
        return "?$encoded"
    }
}
