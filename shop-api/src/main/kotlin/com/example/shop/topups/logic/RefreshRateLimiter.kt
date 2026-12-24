package com.example.shop.topups.logic

import com.example.shop.reconciliation.infrastructure.ReconciliationProperties
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import org.springframework.stereotype.Component

/**
 * Лимит ручной проверки «Проверить сейчас»: не чаще одного обращения к оператору
 * по одному пополнению за интервал (docs/architecture.md, §8 и §12).
 * Один экземпляр сервиса — состояние в памяти (docs/architecture.md, §15).
 */
@Component
internal class RefreshRateLimiter(private val properties: ReconciliationProperties) {

    private val lastCalls = ConcurrentHashMap<Long, Instant>()

    /** true, если обращение к оператору разрешено; отметка времени ставится атомарно. */
    fun tryAcquire(topupId: Long, now: Instant): Boolean {
        // Попутно чистим истёкшие отметки, чтобы карта не росла на длинной дистанции.
        lastCalls.entries.removeIf { (_, calledAt) ->
            Duration.between(calledAt, now) >= properties.refreshLimit
        }
        var acquired = false
        lastCalls.compute(topupId) { _, previous ->
            if (previous == null || Duration.between(previous, now) >= properties.refreshLimit) {
                acquired = true
                now
            } else {
                previous
            }
        }
        return acquired
    }

    /** Сброс состояния между тестами: идентификаторы в тестовой базе начинаются с единицы. */
    internal fun clear() {
        lastCalls.clear()
    }
}
