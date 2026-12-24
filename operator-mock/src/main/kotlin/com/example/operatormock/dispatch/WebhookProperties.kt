package com.example.operatormock.dispatch

import org.springframework.boot.context.properties.ConfigurationProperties

/** Куда и с каким секретом доставлять вебхуки. */
@ConfigurationProperties(prefix = "operator.webhook")
data class WebhookProperties(
    /** Полный адрес доставки в магазин; в compose приходит переменной SHOP_WEBHOOK_URL. */
    val url: String = "http://localhost:8080/api/operator/webhooks",
    /** Секрет подписи HMAC-SHA256, общий с магазином. */
    val secret: String = "dev-secret-change-me",
) {
    init {
        require(url.isNotBlank()) { "operator.webhook.url не может быть пустым" }
        require(secret.isNotBlank()) { "operator.webhook.secret не может быть пустым" }
    }
}
