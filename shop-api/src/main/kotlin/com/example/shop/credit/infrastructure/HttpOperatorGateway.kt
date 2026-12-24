package com.example.shop.credit.infrastructure

import com.example.shop.credit.logic.ConfirmOutcome
import com.example.shop.credit.logic.OperationLookupOutcome
import com.example.shop.credit.logic.OperatorGateway
import com.example.shop.credit.logic.OperationsPageOutcome
import com.example.shop.credit.logic.RegisterOutcome
import com.example.shop.shared.OperatorProperties
import java.net.http.HttpClient
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import org.slf4j.LoggerFactory
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageConversionException
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException

/**
 * HTTP-реализация [OperatorGateway] поверх API мока оператора (docs/architecture.md, §9):
 * регистрация, подтверждение, список изменённых операций с курсором и поиск по ссылке.
 * У каждого вызова свои таймауты; сетевые ошибки и 5xx от оператора — `Unavailable`,
 * чтобы вызывающий код мог вернуть 503 или прервать цикл сверки без порчи состояния.
 */
@Component
internal class HttpOperatorGateway(private val properties: OperatorProperties) : OperatorGateway {

    private val log = LoggerFactory.getLogger(HttpOperatorGateway::class.java)

    private val restClient: RestClient = buildRestClient(properties)

    private val parser = OperatorJsonParser()

    @Suppress("ReturnCount") // отдельные ветки сетевой ошибки и неверного ответа оператора
    override fun register(reference: String, amountMinor: Long, method: String): RegisterOutcome {
        val response = try {
            restClient
                .post()
                .uri("/operator/payments")
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "reference" to reference,
                        "amount_minor" to amountMinor,
                        "method" to method,
                    ),
                )
                .retrieve()
                .toEntity(MAP_TYPE)
        } catch (exception: RestClientException) {
            logUnavailable("register", reference, exception)
            return RegisterOutcome.Unavailable
        } catch (exception: HttpMessageConversionException) {
            logUnavailable("register", reference, exception)
            return RegisterOutcome.Unavailable
        }
        val operationId = response.body?.get("operation_id") as? String
        return if (response.statusCode.is2xxSuccessful && !operationId.isNullOrBlank()) {
            RegisterOutcome.Registered(operationId)
        } else {
            log.atWarn()
                .addKeyValue("topup_id", reference)
                .addKeyValue("http_status", response.statusCode.value())
                .log("Оператор не зарегистрировал платёж")
            RegisterOutcome.Unavailable
        }
    }

    @Suppress("ReturnCount") // отдельные ветки сетевой ошибки и неверного ответа оператора
    override fun confirm(reference: String): ConfirmOutcome {
        val response = try {
            restClient
                .post()
                .uri("/operator/payments/{reference}/confirm", reference)
                .retrieve()
                .toEntity(MAP_TYPE)
        } catch (exception: RestClientException) {
            logUnavailable("confirm", reference, exception)
            return ConfirmOutcome.Unavailable
        } catch (exception: HttpMessageConversionException) {
            logUnavailable("confirm", reference, exception)
            return ConfirmOutcome.Unavailable
        }
        return interpretConfirm(response, reference)
    }

    @Suppress("ReturnCount") // отдельные ветки недоступности и нечитаемого ответа
    override fun listOperations(updatedSince: Instant, cursor: String?, limit: Int): OperationsPageOutcome {
        val response = try {
            restClient
                .get()
                .uri { builder ->
                    builder.path("/operator/operations")
                        .queryParam("updated_since", updatedSince.toString())
                        .queryParam("limit", limit)
                        .apply { if (!cursor.isNullOrBlank()) queryParam("cursor", cursor) }
                        .build()
                }
                .retrieve()
                .toEntity(String::class.java)
        } catch (exception: RestClientException) {
            logUnavailable("list_operations", reference = null, exception)
            return OperationsPageOutcome.Unavailable
        } catch (exception: HttpMessageConversionException) {
            logUnavailable("list_operations", reference = null, exception)
            return OperationsPageOutcome.Unavailable
        }
        if (!response.statusCode.is2xxSuccessful) {
            log.atWarn()
                .addKeyValue("operator_call", "list_operations")
                .addKeyValue("http_status", response.statusCode.value())
                .log("Оператор не отдал список операций")
            return OperationsPageOutcome.Unavailable
        }
        return parser.parseOperationsPage(response.body.orEmpty())
    }

    @Suppress("ReturnCount") // 404 — ожидаемый исход, остальные ошибки — недоступность
    override fun findByReference(reference: String): OperationLookupOutcome {
        val response = try {
            restClient
                .get()
                .uri("/operator/operations/by-reference/{reference}", reference)
                .retrieve()
                .toEntity(String::class.java)
        } catch (exception: RestClientResponseException) {
            if (exception.statusCode.value() == STATUS_NOT_FOUND) {
                return OperationLookupOutcome.NotFound
            }
            logUnavailable("find_by_reference", reference, exception)
            return OperationLookupOutcome.Unavailable
        } catch (exception: RestClientException) {
            logUnavailable("find_by_reference", reference, exception)
            return OperationLookupOutcome.Unavailable
        } catch (exception: HttpMessageConversionException) {
            logUnavailable("find_by_reference", reference, exception)
            return OperationLookupOutcome.Unavailable
        }
        return when {
            response.statusCode.is2xxSuccessful -> parser.parseOperation(response.body.orEmpty(), reference)
            response.statusCode.value() == STATUS_NOT_FOUND -> OperationLookupOutcome.NotFound
            else -> {
                log.atWarn()
                    .addKeyValue("topup_id", reference)
                    .addKeyValue("operator_call", "find_by_reference")
                    .addKeyValue("http_status", response.statusCode.value())
                    .log("Оператор не отдал операцию по ссылке")
                OperationLookupOutcome.Unavailable
            }
        }
    }

    private fun interpretConfirm(
        response: ResponseEntity<Map<String, Any?>>,
        reference: String,
    ): ConfirmOutcome = when {
        response.statusCode.is2xxSuccessful -> ConfirmOutcome.Confirmed(
            authorizedAt = (response.body?.get("authorized_at") as? String)?.let { parseInstant(it) },
        )
        response.statusCode.value() == STATUS_NOT_FOUND -> ConfirmOutcome.NotFound
        response.statusCode.value() == STATUS_CONFLICT -> ConfirmOutcome.PaymentFailed
        else -> {
            log.atWarn()
                .addKeyValue("topup_id", reference)
                .addKeyValue("http_status", response.statusCode.value())
                .log("Оператор не подтвердил платёж")
            ConfirmOutcome.Unavailable
        }
    }

    private fun parseInstant(raw: String): Instant? = try {
        Instant.parse(raw)
    } catch (exception: DateTimeParseException) {
        log.atWarn().setCause(exception).log("Оператор вернул время оплаты не в формате ISO-8601")
        null
    }

    private fun logUnavailable(operation: String, reference: String?, exception: Throwable) {
        val event = log.atWarn()
        if (reference != null) {
            event.addKeyValue("topup_id", reference)
        }
        event
            .addKeyValue("operator_call", operation)
            .addKeyValue("reason", exception.javaClass.simpleName)
            .log("Оператор недоступен")
    }

    private fun buildRestClient(properties: OperatorProperties): RestClient {
        val httpClient = HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout)
            .build()
        val requestFactory = JdkClientHttpRequestFactory(httpClient)
        requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeout.toMillis()))
        return RestClient.builder()
            .baseUrl(properties.normalizedBaseUrl)
            .requestFactory(requestFactory)
            // Любой статус возвращается значением: классификация — дело шлюза.
            .defaultStatusHandler({ _ -> false }, { _, _ -> })
            .build()
    }

    private companion object {
        const val STATUS_NOT_FOUND = 404
        const val STATUS_CONFLICT = 409

        val MAP_TYPE = object : ParameterizedTypeReference<Map<String, Any?>>() {}
    }
}
