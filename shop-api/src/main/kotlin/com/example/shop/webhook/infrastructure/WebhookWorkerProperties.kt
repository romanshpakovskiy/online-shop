package com.example.shop.webhook.infrastructure

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Настройки воркера вебхуков (docs/architecture.md, §7 и §12).
 * Значения по умолчанию — для демо; в тестах интервалы и паузы уменьшаются.
 */
@ConfigurationProperties(prefix = "webhook.worker")
data class WebhookWorkerProperties(
    /** Интервал опроса очереди inbox. */
    val pollInterval: Duration = Duration.ofMillis(DEFAULT_POLL_INTERVAL_MILLIS),
    /** Число потоков, разбирающих очередь параллельно. */
    val threads: Int = 4,
    /** Сколько событий один поток разбирает за один проход. */
    val batchSize: Int = 50,
    /** После скольких неудачных попыток событие становится DEAD. */
    val maxAttempts: Int = 5,
    /** Паузы перед повтором после неудачной попытки: 1 с, 5 с, 30 с, 2 мин; пятая неудача — DEAD. */
    val retryDelays: List<Duration> = DEFAULT_RETRY_DELAYS,
) {
    init {
        require(!pollInterval.isNegative && !pollInterval.isZero) {
            "webhook.worker.poll-interval должен быть положительным"
        }
        require(threads > 0) { "webhook.worker.threads должно быть больше нуля" }
        require(batchSize > 0) { "webhook.worker.batch-size должно быть больше нуля" }
        require(maxAttempts > 0) { "webhook.worker.max-attempts должно быть больше нуля" }
        require(retryDelays.isNotEmpty()) { "webhook.worker.retry-delays не может быть пустым" }
        require(retryDelays.all { !it.isNegative }) {
            "webhook.worker.retry-delays не может содержать отрицательные паузы"
        }
    }

    /** Пауза перед повтором после неудачной попытки номер `attempt` (с единицы). */
    fun retryDelayFor(attempt: Int): Duration {
        val index = (attempt - 1).coerceIn(0, retryDelays.lastIndex)
        return retryDelays[index]
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MILLIS = 200L

        val DEFAULT_RETRY_DELAYS: List<Duration> = listOf(
            Duration.ofSeconds(1),
            Duration.ofSeconds(5),
            Duration.ofSeconds(30),
            Duration.ofMinutes(2),
        )
    }
}
