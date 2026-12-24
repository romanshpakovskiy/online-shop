package com.example.operatormock.support

import java.time.Instant
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.client.RestClient

/** Тонкий клиент API мока для тестов: любой статус приходит в ResponseEntity, без исключений. */
class OperatorApi(private val client: RestClient) {

    fun register(
        reference: String,
        amountMinor: Long = DEFAULT_AMOUNT_MINOR,
        method: String = "APPLE_PAY",
    ): ResponseEntity<Map<String, Any?>> = client.post()
        .uri("/operator/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .body(mapOf("reference" to reference, "amount_minor" to amountMinor, "method" to method))
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun confirm(reference: String): ResponseEntity<Map<String, Any?>> = client.post()
        .uri("/operator/payments/{reference}/confirm", reference)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    /** Регистрация произвольным телом — для проверок ошибок контракта. */
    fun registerRaw(body: Map<String, Any?>): ResponseEntity<Map<String, Any?>> = client.post()
        .uri("/operator/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun list(
        updatedSince: String? = null,
        limit: Int? = null,
        cursor: String? = null,
    ): ResponseEntity<Map<String, Any?>> {
        val query = buildList {
            updatedSince?.let { add("updated_since=$it") }
            limit?.let { add("limit=$it") }
            cursor?.let { add("cursor=$it") }
        }.joinToString("&")
        val path = if (query.isEmpty()) "/operator/operations" else "/operator/operations?$query"
        return client.get()
            .uri(path)
            .retrieve()
            .onStatus(ANY_STATUS) { _, _ -> }
            .toEntity(TYPE_REF)
    }

    fun byId(operationId: String): ResponseEntity<Map<String, Any?>> = client.get()
        .uri("/operator/operations/{id}", operationId)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun byReference(reference: String): ResponseEntity<Map<String, Any?>> = client.get()
        .uri("/operator/operations/by-reference/{reference}", reference)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun getFaults(): ResponseEntity<Map<String, Any?>> = client.get()
        .uri("/admin/faults")
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun putFaults(body: Map<String, Any?>): ResponseEntity<Map<String, Any?>> = client.put()
        .uri("/admin/faults")
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun putFaultsRaw(body: Any): ResponseEntity<Map<String, Any?>> = client.put()
        .uri("/admin/faults")
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun failPayment(reference: String): ResponseEntity<Map<String, Any?>> = client.post()
        .uri("/admin/payments/{reference}/fail", reference)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun redeliver(reference: String): ResponseEntity<Map<String, Any?>> = client.post()
        .uri("/admin/payments/{reference}/redeliver", reference)
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun deliveries(
        status: String? = null,
        limit: Int? = null,
        offset: Int? = null,
    ): ResponseEntity<Map<String, Any?>> {
        val query = buildList {
            status?.let { add("status=$it") }
            limit?.let { add("limit=$it") }
            offset?.let { add("offset=$it") }
        }.joinToString("&")
        val path = if (query.isEmpty()) "/admin/deliveries" else "/admin/deliveries?$query"
        return client.get()
            .uri(path)
            .retrieve()
            .onStatus(ANY_STATUS) { _, _ -> }
            .toEntity(TYPE_REF)
    }

    fun flush(): ResponseEntity<Map<String, Any?>> = client.post()
        .uri("/admin/dispatch/flush")
        .retrieve()
        .onStatus(ANY_STATUS) { _, _ -> }
        .toEntity(TYPE_REF)

    fun prometheus(): String = client.get()
        .uri("/actuator/prometheus")
        .retrieve()
        .body(String::class.java)
        .orEmpty()

    companion object {
        const val DEFAULT_AMOUNT_MINOR = 5000L

        private val TYPE_REF = object : ParameterizedTypeReference<Map<String, Any?>>() {}
        private val ANY_STATUS: (org.springframework.http.HttpStatusCode) -> Boolean = { _ -> true }
    }
}

// Доступ к значениям ответа без лишних приведений в каждом тесте.

fun Map<String, Any?>.text(key: String): String = getValue(key) as String

fun Map<String, Any?>.optionalText(key: String): String? = getValue(key) as String?

fun Map<String, Any?>.number(key: String): Long = (getValue(key) as Number).toLong()

fun Map<String, Any?>.flag(key: String): Boolean = getValue(key) as Boolean

fun Map<String, Any?>.moment(key: String): Instant = Instant.parse(getValue(key) as String)

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.items(): List<Map<String, Any?>> = getValue("items") as List<Map<String, Any?>>
