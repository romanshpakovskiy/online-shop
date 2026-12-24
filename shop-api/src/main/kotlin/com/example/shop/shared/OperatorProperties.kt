package com.example.shop.shared

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Настройки платёжного оператора и подписи его вебхуков (docs/architecture.md, §7).
 * Значения приходят из окружения (`OPERATOR_BASE_URL`, `OPERATOR_WEBHOOK_SECRET`);
 * по умолчанию — локальный мок и демо-секрет из compose.
 */
@ConfigurationProperties(prefix = "operator")
data class OperatorProperties(
    /** Базовый адрес API оператора; слэш в конце не нужен, но допускается. */
    val baseUrl: String = DEFAULT_BASE_URL,
    /** Таймаут соединения для каждого вызова оператора. */
    val connectTimeout: Duration = DEFAULT_CONNECT_TIMEOUT,
    /** Таймаут чтения для каждого вызова оператора. */
    val readTimeout: Duration = DEFAULT_READ_TIMEOUT,
    /** Секрет подписи вебхуков. */
    val webhook: OperatorWebhookProperties = OperatorWebhookProperties(),
) {
    init {
        require(baseUrl.isNotBlank()) { "operator.base-url не может быть пустым" }
        require(!connectTimeout.isNegative && !connectTimeout.isZero) {
            "operator.connect-timeout должен быть положительным"
        }
        require(!readTimeout.isNegative && !readTimeout.isZero) {
            "operator.read-timeout должен быть положительным"
        }
    }

    /** Нормализованный базовый адрес без завершающего слэша. */
    val normalizedBaseUrl: String get() = baseUrl.trimEnd('/')

    companion object {
        const val DEFAULT_BASE_URL = "http://localhost:8081"
        val DEFAULT_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)
        val DEFAULT_READ_TIMEOUT: Duration = Duration.ofSeconds(5)
    }
}

/** Секрет HMAC-SHA256 подписи вебхуков, общий с моком оператора. */
data class OperatorWebhookProperties(
    val secret: String = DEFAULT_SECRET,
) {
    init {
        require(secret.isNotBlank()) { "operator.webhook.secret не может быть пустым" }
    }

    companion object {
        const val DEFAULT_SECRET = "dev-secret-change-me"
    }
}
