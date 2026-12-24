package com.example.shop.reconciliation.logic

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * Метрики сверки (docs/architecture.md, §13): итог циклов, брошенные циклы,
 * восстановленные и истёкшие пополнения. Имена и теги — часть наблюдаемости.
 */
@Component
internal class ReconciliationMetrics(private val meterRegistry: MeterRegistry) {

    fun runFinished(result: String) {
        meterRegistry.counter(METRIC_RUNS, "result", result).increment()
    }

    fun staleRuns(count: Int) {
        if (count > 0) {
            meterRegistry.counter(METRIC_STALE_RUNS).increment(count.toDouble())
        }
    }

    fun credited() {
        meterRegistry.counter(METRIC_CREDITED).increment()
    }

    fun expired() {
        meterRegistry.counter(METRIC_EXPIRED).increment()
    }

    private companion object {
        const val METRIC_RUNS = "reconciliation_runs_total"
        const val METRIC_STALE_RUNS = "reconciliation_stale_runs_total"
        const val METRIC_CREDITED = "reconciliation_credited_total"
        const val METRIC_EXPIRED = "reconciliation_expired_total"
    }
}
