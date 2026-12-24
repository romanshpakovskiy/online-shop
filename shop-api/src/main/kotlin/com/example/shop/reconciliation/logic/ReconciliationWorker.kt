package com.example.shop.reconciliation.logic

import com.example.shop.reconciliation.infrastructure.ReconciliationProperties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component

/**
 * Фоновый воркер сверки (docs/architecture.md, §8 и ADR-0003): раз в настроенный
 * интервал запускает цикл. Взаимоисключение и состояние — в PostgreSQL, поэтому
 * перезапуск не блокирует сверку и не теряет водяной знак.
 */
@Component
internal class ReconciliationWorker(
    private val properties: ReconciliationProperties,
    private val service: ReconciliationService,
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(ReconciliationWorker::class.java)

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "reconciliation-worker").apply { isDaemon = true }
    }

    @Volatile
    private var running = false

    override fun start() {
        running = true
        val interval = properties.interval.toMillis()
        executor.scheduleWithFixedDelay({ runSafely() }, interval, interval, TimeUnit.MILLISECONDS)
        log.atInfo()
            .addKeyValue("interval_ms", interval)
            .log("Воркер сверки запущен")
    }

    override fun stop() {
        running = false
        executor.shutdownNow()
    }

    override fun isRunning(): Boolean = running

    /** Один плановый цикл; ошибка не должна убивать расписание воркера. */
    @Suppress("TooGenericExceptionCaught") // цикл обязан пережить любую ошибку итерации
    private fun runSafely() {
        if (!running) {
            return
        }
        try {
            service.runScheduledCycle()
        } catch (exception: Exception) {
            if (running) {
                log.atError().setCause(exception).log("Запуск цикла сверки упал")
            }
        }
    }
}
