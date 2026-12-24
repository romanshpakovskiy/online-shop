package com.example.shop.webhook.logic

import com.example.shop.webhook.infrastructure.WebhookWorkerProperties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component

/**
 * Воркер inbox вебхуков (ADR-0001): потоки опрашивают очередь с заданным интервалом
 * и разбирают пачки событий. Состояние и блокировки — в PostgreSQL, поэтому принятое
 * событие переживает перезапуск процесса и будет обработано после старта.
 */
@Component
internal class WebhookInboxWorker(
    private val properties: WebhookWorkerProperties,
    private val processor: WebhookEventProcessor,
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(WebhookInboxWorker::class.java)

    private val executor = Executors.newScheduledThreadPool(properties.threads) { runnable ->
        Thread(runnable, "webhook-inbox-worker").apply { isDaemon = true }
    }

    @Volatile
    private var running = false

    override fun start() {
        running = true
        val interval = properties.pollInterval.toMillis()
        repeat(properties.threads) {
            executor.scheduleWithFixedDelay({ drainSafely() }, interval, interval, TimeUnit.MILLISECONDS)
        }
        log.atInfo()
            .addKeyValue("threads", properties.threads)
            .addKeyValue("batch_size", properties.batchSize)
            .addKeyValue("poll_interval_ms", interval)
            .log("Воркер вебхуков запущен")
    }

    override fun stop() {
        running = false
        executor.shutdownNow()
    }

    override fun isRunning(): Boolean = running

    /** Один проход: до `batch-size` событий; ошибка не должна убивать цикл планировщика. */
    @Suppress("TooGenericExceptionCaught") // цикл обязан пережить любую ошибку итерации
    private fun drainSafely() {
        if (!running) {
            return
        }
        try {
            var processed = 0
            while (running && processed < properties.batchSize) {
                if (!processor.processNext()) {
                    break
                }
                processed++
            }
        } catch (exception: Exception) {
            if (running) {
                log.atError().setCause(exception).log("Разбор очереди вебхуков упал")
            }
        }
    }
}
