package com.example.shop.webhook.logic

import com.example.shop.webhook.infrastructure.WebhookInboxRepository
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import java.time.Duration
import java.time.Instant
import org.springframework.beans.factory.InitializingBean
import org.springframework.stereotype.Component

/**
 * Метрики очереди inbox (docs/architecture.md, §13): сколько вебхуков ждут обработки
 * и как долго ждёт старейший. Регистрируются как gauge и читают состояние из PostgreSQL
 * в момент scrape, поэтому отражают и перезапуск, и остановленного воркера.
 */
@Component
internal class WebhookInboxMetrics(
    private val meterRegistry: MeterRegistry,
    private val repository: WebhookInboxRepository,
) : InitializingBean {

    override fun afterPropertiesSet() {
        Gauge.builder(METRIC_PENDING, repository) { repo -> repo.countPending().toDouble() }
            .description("Сколько вебхуков ждут обработки в inbox")
            .register(meterRegistry)
        Gauge.builder(METRIC_OLDEST_AGE, repository) { repo -> oldestAgeSeconds(repo) }
            .description("Возраст старейшего ожидающего вебхука в inbox, секунды")
            .register(meterRegistry)
    }

    private fun oldestAgeSeconds(repo: WebhookInboxRepository): Double {
        val oldest = repo.oldestPendingReceivedAt() ?: return 0.0
        return Duration.between(oldest, Instant.now()).toMillis().coerceAtLeast(0L) / MILLIS_PER_SECOND
    }

    private companion object {
        const val METRIC_PENDING = "webhook_inbox_pending"
        const val METRIC_OLDEST_AGE = "webhook_inbox_oldest_age_seconds"
        const val MILLIS_PER_SECOND = 1000.0
    }
}
