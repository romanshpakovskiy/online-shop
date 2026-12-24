package com.example.shop.reconciliation.infrastructure

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Настройки фоновой сверки и ручной проверки (docs/architecture.md, §8 и §12).
 * Значения по умолчанию — для демо; в тестах интервалы и пороги уменьшаются
 * или увеличиваются через свойства Spring.
 */
@ConfigurationProperties(prefix = "reconciliation")
data class ReconciliationProperties(
    /** Интервал между циклами сверки; один цикл за раз. */
    val interval: Duration = Duration.ofSeconds(DEFAULT_INTERVAL_SECONDS),
    /** Перекрытие окна чтения операций: страхует от расхождения часов. */
    val overlap: Duration = Duration.ofMinutes(DEFAULT_OVERLAP_MINUTES),
    /** Записи RUNNING старше этого срока считаются прерванными перезапуском. */
    val staleRunTimeout: Duration = Duration.ofSeconds(DEFAULT_STALE_RUN_TIMEOUT_SECONDS),
    /** Пополнение в обработке старше этого срока считается зависшим. */
    val stuckTopupThreshold: Duration = Duration.ofMinutes(DEFAULT_STUCK_THRESHOLD_MINUTES),
    /** Сколько зависших пополнений проверять за один цикл. */
    val stuckTopupBatchSize: Int = DEFAULT_STUCK_BATCH_SIZE,
    /** Размер страницы списка операций оператора. */
    val operatorPageSize: Int = DEFAULT_OPERATOR_PAGE_SIZE,
    /** Не чаще одного обращения к оператору по одному пополнению за этот интервал. */
    val refreshLimit: Duration = Duration.ofSeconds(DEFAULT_REFRESH_LIMIT_SECONDS),
    /** Размер журнала сверки по умолчанию для GET /api/reconciliation/runs. */
    val runsDefaultLimit: Int = DEFAULT_RUNS_LIMIT,
    /** Наибольший допустимый размер журнала сверки. */
    val runsMaxLimit: Int = DEFAULT_RUNS_MAX_LIMIT,
) {
    init {
        require(!interval.isNegative && !interval.isZero) {
            "reconciliation.interval должен быть положительным"
        }
        require(!overlap.isNegative) { "reconciliation.overlap не может быть отрицательным" }
        require(!staleRunTimeout.isNegative && !staleRunTimeout.isZero) {
            "reconciliation.stale-run-timeout должен быть положительным"
        }
        require(!stuckTopupThreshold.isNegative && !stuckTopupThreshold.isZero) {
            "reconciliation.stuck-topup-threshold должен быть положительным"
        }
        require(stuckTopupBatchSize > 0) {
            "reconciliation.stuck-topup-batch-size должно быть больше нуля"
        }
        require(operatorPageSize > 0) {
            "reconciliation.operator-page-size должно быть больше нуля"
        }
        require(!refreshLimit.isNegative && !refreshLimit.isZero) {
            "reconciliation.refresh-limit должен быть положительным"
        }
        require(runsDefaultLimit > 0) { "reconciliation.runs-default-limit должно быть больше нуля" }
        require(runsMaxLimit >= runsDefaultLimit) {
            "reconciliation.runs-max-limit не может быть меньше runs-default-limit"
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_SECONDS = 20L
        const val DEFAULT_OVERLAP_MINUTES = 5L
        const val DEFAULT_STALE_RUN_TIMEOUT_SECONDS = 60L
        const val DEFAULT_STUCK_THRESHOLD_MINUTES = 10L
        const val DEFAULT_STUCK_BATCH_SIZE = 100
        const val DEFAULT_OPERATOR_PAGE_SIZE = 500
        const val DEFAULT_REFRESH_LIMIT_SECONDS = 2L
        const val DEFAULT_RUNS_LIMIT = 50
        const val DEFAULT_RUNS_MAX_LIMIT = 200
    }
}
