package com.example.operatormock.dispatch

import com.example.operatormock.dispatch.infrastructure.DeliveryRepository
import com.example.operatormock.dispatch.infrastructure.DeliveryRow
import com.example.operatormock.dispatch.infrastructure.WebhookSender
import io.micrometer.core.instrument.MeterRegistry
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component

/**
 * Диспетчер доставок вебхуков (architecture.md, §9 и §12): опрос очереди
 * каждые `poll-interval`, партии до `batch-size` строк `FOR UPDATE SKIP LOCKED`,
 * доставка параллельно в `threads` потоков. Повторы с нарастающей паузой
 * 1 → 2 → 4 … до 10 с; после `max-attempts` попыток — EXHAUSTED и метрика.
 * Задания живут в базе, поэтому переживают перезапуск.
 */
@Suppress("LongParameterList") // явные зависимости Spring-компонента
@Component
class WebhookDispatcher(
    private val properties: DispatcherProperties,
    private val webhookProperties: WebhookProperties,
    private val repository: DeliveryRepository,
    private val signer: WebhookSigner,
    private val sender: WebhookSender,
    private val meterRegistry: MeterRegistry,
    private val faultState: FaultState,
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(WebhookDispatcher::class.java)

    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "webhook-dispatcher-poll").apply { isDaemon = true }
    }

    private val workers = Executors.newFixedThreadPool(properties.threads) { runnable ->
        Thread(runnable, "webhook-dispatcher-worker").apply { isDaemon = true }
    }

    @Volatile
    private var running = false

    @Volatile
    private var pollFuture: ScheduledFuture<*>? = null

    override fun start() {
        running = true
        val interval = properties.pollInterval.toMillis()
        pollFuture = scheduler.scheduleWithFixedDelay(
            { pollSafely() },
            interval,
            interval,
            TimeUnit.MILLISECONDS,
        )
        log.atInfo()
            .addKeyValue("threads", properties.threads)
            .addKeyValue("batch_size", properties.batchSize)
            .addKeyValue("poll_interval_ms", interval)
            .log("Диспетчер доставок запущен")
    }

    override fun stop() {
        running = false
        pollFuture?.cancel(false)
        scheduler.shutdownNow()
        workers.shutdownNow()
    }

    override fun isRunning(): Boolean = running

    /** Одна итерация опроса; ошибка не должна убить цикл планировщика. */
    @Suppress("TooGenericExceptionCaught") // цикл обязан пережить любую ошибку итерации
    private fun pollSafely() {
        try {
            pollOnce()
        } catch (exception: Exception) {
            if (running) {
                log.atError().setCause(exception).log("Опрос очереди доставок упал")
            }
        }
    }

    private fun pollOnce() {
        if (faultState.snapshot().holdDelivery) {
            // Режим hold_delivery: копим доставки до POST /admin/dispatch/flush.
            return
        }
        val batch = repository.claimBatch(properties.batchSize, properties.claimLease)
        for (job in batch) {
            try {
                workers.execute { runDelivery(job) }
            } catch (exception: RejectedExecutionException) {
                // Остановка на исполнении: задание останется в очереди и вернётся после аренды.
                if (running) {
                    log.atWarn().setCause(exception).log("Партия не принята: рабочие потоки остановлены")
                }
                break
            }
        }
    }

    /** Немедленный опрос после FLUSH, не дожидаясь периода poll-interval. */
    fun wakeUp() {
        if (!running) {
            return
        }
        try {
            scheduler.execute { pollSafely() }
        } catch (exception: RejectedExecutionException) {
            log.atDebug().setCause(exception).log("Планировщик остановлен, FLUSH не запустил опрос")
        }
    }

    /** Задание не должно потерять ошибку в пуле потоков: падение вне попытки пишем в журнал. */
    @Suppress("TooGenericExceptionCaught") // последний рубеж воркера, иначе ошибка исчезнет молча
    private fun runDelivery(job: DeliveryRow) {
        try {
            deliverOnce(job)
        } catch (exception: Exception) {
            log.atError()
                .addKeyValue("event_id", job.eventId)
                .addKeyValue("reference", job.reference)
                .setCause(exception)
                .log("Попытка доставки упала")
        }
    }

    @Suppress("TooGenericExceptionCaught") // любая ошибка отправки — неудачная попытка, а не потеря задания
    private fun deliverOnce(job: DeliveryRow) {
        val attempt = job.attempts + 1
        val duplicate = faultState.snapshot().webhookDuplicate
        fun sendOnce(): String? {
            val signature = signer.sign(job.payload, Instant.now())
            val status = sender.deliver(webhookProperties.url, signature, job.payload)
            return if (status.is2xxSuccessful) null else "HTTP ${status.value()}"
        }
        val failureReason = try {
            val first = sendOnce()
            if (first == null && duplicate) {
                // Режим webhook_duplicate: то же тело и тот же event_id уходят второй раз.
                // Исход дубля не меняет успешность первой доставки и не запускает повтор.
                val duplicateFailure = try {
                    sendOnce()
                } catch (exception: RuntimeException) {
                    exception.message ?: exception.javaClass.simpleName
                }
                if (duplicateFailure != null) {
                    log.atWarn()
                        .addKeyValue("event_id", job.eventId)
                        .addKeyValue("reference", job.reference)
                        .addKeyValue("reason", duplicateFailure)
                        .log("Повторная отправка дубля не удалась, первая доставка успешна")
                }
                null
            } else {
                first
            }
        } catch (exception: RuntimeException) {
            exception.message ?: exception.javaClass.simpleName
        }
        if (failureReason == null) {
            repository.markDelivered(job.id, attempt, Instant.now())
            log.atInfo()
                .addKeyValue("event_id", job.eventId)
                .addKeyValue("reference", job.reference)
                .addKeyValue("attempt", attempt)
                .addKeyValue("duplicate", duplicate)
                .log("Вебхук доставлен")
        } else {
            handleFailure(job, attempt, failureReason)
        }
    }

    private fun handleFailure(job: DeliveryRow, attempt: Int, reason: String) {
        val now = Instant.now()
        if (attempt >= properties.maxAttempts) {
            repository.markExhausted(job.id, attempt, now)
            meterRegistry.counter(EXHAUSTED_METRIC).increment()
            log.atWarn()
                .addKeyValue("event_id", job.eventId)
                .addKeyValue("reference", job.reference)
                .addKeyValue("attempts", attempt)
                .addKeyValue("reason", reason)
                .log("Доставка исчерпана")
        } else {
            val delay = backoff(attempt)
            repository.markRetry(job.id, attempt, now.plus(delay))
            log.atWarn()
                .addKeyValue("event_id", job.eventId)
                .addKeyValue("reference", job.reference)
                .addKeyValue("attempt", attempt)
                .addKeyValue("retry_in_ms", delay.toMillis())
                .addKeyValue("reason", reason)
                .log("Повтор доставки")
        }
    }

    /** Нарастающая пауза: backoff-initial, затем удвоение до backoff-max. */
    private fun backoff(attempt: Int): Duration {
        val shift = (attempt - 1).coerceAtMost(SHIFT_LIMIT)
        val exponential = properties.backoffInitial.multipliedBy(1L shl shift)
        return if (exponential < properties.backoffMax) exponential else properties.backoffMax
    }

    private companion object {
        const val EXHAUSTED_METRIC = "deliveries_exhausted_total"

        // Предел сдвига защищает от переполнения умножения при больших номерах попыток.
        const val SHIFT_LIMIT = 20
    }
}
