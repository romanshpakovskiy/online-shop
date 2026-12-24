package com.example.operatormock.dispatch

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Параметры диспетчера доставок (architecture.md, §9 и §12).
 * Все значения маленькие в тестах: интеграционные сценарии T-10/T-11
 * запускают мок с короткими интервалами (AGENTS.md, задача T-03).
 */
@ConfigurationProperties(prefix = "operator.dispatcher")
data class DispatcherProperties(
    /** Потоки доставки. */
    val threads: Int = DEFAULT_THREADS,
    /** Размер партии, забираемой из базы за один опрос. */
    val batchSize: Int = DEFAULT_BATCH_SIZE,
    /** Период опроса очереди. */
    val pollInterval: Duration = DEFAULT_POLL_INTERVAL,
    /** Первая пауза повтора после неудачной попытки. */
    val backoffInitial: Duration = DEFAULT_BACKOFF_INITIAL,
    /** Предел паузы повтора: 1 → 2 → 4 … до этого значения. */
    val backoffMax: Duration = DEFAULT_BACKOFF_MAX,
    /** После стольких попыток доставка становится EXHAUSTED. */
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    /** Аренда задания: на сколько отодвинуть next_attempt_at, чтобы параллельный забор не взял то же задание. */
    val claimLease: Duration = DEFAULT_CLAIM_LEASE,
    /** Таймаут установления соединения при доставке. */
    val connectTimeout: Duration = DEFAULT_CONNECT_TIMEOUT,
    /** Таймаут чтения ответа при доставке. */
    val readTimeout: Duration = DEFAULT_READ_TIMEOUT,
) {
    init {
        require(threads > 0) { "operator.dispatcher.threads должен быть положительным" }
        require(batchSize > 0) { "operator.dispatcher.batch-size должен быть положительным" }
        require(pollInterval > Duration.ZERO) { "operator.dispatcher.poll-interval должен быть положительным" }
        require(backoffInitial > Duration.ZERO) {
            "operator.dispatcher.backoff-initial должен быть положительным"
        }
        require(backoffMax > Duration.ZERO) { "operator.dispatcher.backoff-max должен быть положительным" }
        require(maxAttempts > 0) { "operator.dispatcher.max-attempts должен быть положительным" }
        require(claimLease > Duration.ZERO) { "operator.dispatcher.claim-lease должен быть положительным" }
    }

    companion object {
        // Ориентиры из architecture.md, §12: 16 потоков, партии по 500, опрос 100 мс.
        const val DEFAULT_THREADS = 16
        const val DEFAULT_BATCH_SIZE = 500
        const val DEFAULT_MAX_ATTEMPTS = 200

        val DEFAULT_POLL_INTERVAL: Duration = Duration.ofMillis(100)
        val DEFAULT_BACKOFF_INITIAL: Duration = Duration.ofSeconds(1)
        val DEFAULT_BACKOFF_MAX: Duration = Duration.ofSeconds(10)
        val DEFAULT_CLAIM_LEASE: Duration = Duration.ofSeconds(10)
        val DEFAULT_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)
        val DEFAULT_READ_TIMEOUT: Duration = Duration.ofSeconds(5)
    }
}
