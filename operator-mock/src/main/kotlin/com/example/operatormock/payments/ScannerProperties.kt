package com.example.operatormock.payments

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/** Настройки сканера жизненного цикла. */
@ConfigurationProperties(prefix = "operator.scanner")
data class ScannerProperties(
    /** Период опроса базы: `confirm_due_at <= now()` читается по этому интервалу. */
    val interval: Duration = DEFAULT_INTERVAL,
) {
    init {
        require(!interval.isNegative && interval > Duration.ZERO) {
            "operator.scanner.interval должен быть положительным"
        }
    }

    companion object {
        val DEFAULT_INTERVAL: Duration = Duration.ofMillis(500)
    }
}
