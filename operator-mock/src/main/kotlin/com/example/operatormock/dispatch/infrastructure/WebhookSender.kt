package com.example.operatormock.dispatch.infrastructure

import com.example.operatormock.dispatch.DispatcherProperties
import java.net.http.HttpClient
import java.time.Duration
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/**
 * HTTP-доставка вебхука. Клиент собран вручную через RestClient.builder():
 * автоконфигурация не учитывает таймауты доставки (AGENTS.md, задача T-03).
 * Вызовы диспетчера всегда вне транзакции.
 */
@Component
class WebhookSender(private val properties: DispatcherProperties) {

    private val restClient: RestClient = buildRestClient(properties)

    /**
     * Отправляет подписанное тело; возвращает код ответа магазина.
     * Сетевые ошибки пробрасываются как RestClientException — их классифицирует диспетчер.
     */
    fun deliver(url: String, signature: String, body: String): HttpStatusCode = restClient
        .post()
        .uri(url)
        .contentType(MediaType.APPLICATION_JSON)
        .header(SIGNATURE_HEADER, signature)
        .body(body)
        .retrieve()
        .toBodilessEntity()
        .statusCode

    private fun buildRestClient(properties: DispatcherProperties): RestClient {
        val httpClient = HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout)
            .build()
        val requestFactory = JdkClientHttpRequestFactory(httpClient)
        requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeout.toMillis()))
        return RestClient.builder()
            .requestFactory(requestFactory)
            // Никакой статус сам по себе не исключение: успешность доставки решает диспетчер.
            .defaultStatusHandler({ _ -> false }, { _, _ -> })
            .build()
    }

    private companion object {
        const val SIGNATURE_HEADER = "X-Operator-Signature"
    }
}
