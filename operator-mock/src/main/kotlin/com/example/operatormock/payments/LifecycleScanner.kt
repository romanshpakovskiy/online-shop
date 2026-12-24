package com.example.operatormock.payments

import com.example.operatormock.dispatch.DeliveryQueue
import com.example.operatormock.dispatch.WebhookEvent
import com.example.operatormock.dispatch.WebhookEventType
import com.example.operatormock.payments.infrastructure.PaymentRepository
import com.example.operatormock.payments.infrastructure.PaymentRow
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * Сканер жизненного цикла (architecture.md, §9): доводит платежи AUTHORIZED
 * с вышедшим `confirm_due_at` до конечного состояния. Состояние живёт в базе,
 * а не в таймерах, поэтому переход переживает перезапуск мока. Переход и
 * постановка события в доставку — одна транзакция: событие не теряется.
 */
@Component
class LifecycleScanner(
    private val properties: ScannerProperties,
    private val repository: PaymentRepository,
    private val deliveryQueue: DeliveryQueue,
    private val completionPolicy: CompletionPolicy,
    private val transactions: TransactionTemplate,
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(LifecycleScanner::class.java)

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "lifecycle-scanner").apply { isDaemon = true }
    }

    @Volatile
    private var running = false

    @Volatile
    private var scheduledFuture: ScheduledFuture<*>? = null

    override fun start() {
        running = true
        val interval = properties.interval.toMillis()
        scheduledFuture = executor.scheduleWithFixedDelay(
            { scanSafely() },
            interval,
            interval,
            TimeUnit.MILLISECONDS,
        )
        log.atInfo()
            .addKeyValue("interval_ms", interval)
            .log("Сканер жизненного цикла запущен")
    }

    override fun stop() {
        running = false
        scheduledFuture?.cancel(false)
        executor.shutdownNow()
    }

    override fun isRunning(): Boolean = running

    /** Итерация скана; ошибка не должна убить цикл планировщика. */
    @Suppress("TooGenericExceptionCaught") // цикл обязан пережить любую ошибку итерации
    private fun scanSafely() {
        try {
            scanOnce()
        } catch (exception: Exception) {
            if (running) {
                log.atError().setCause(exception).log("Итерация сканера жизненного цикла упала")
            }
        }
    }

    /** Один проход: из-за условного UPDATE повторный проход по тем же платежам безопасен. */
    fun scanOnce() {
        val now = Instant.now()
        val due = repository.findDueForCompletion(now, SCAN_BATCH)
        for (payment in due) {
            complete(payment, now)
        }
    }

    private fun complete(payment: PaymentRow, now: Instant) {
        val outcome = completionPolicy.resolveOutcome(payment)
        val transitioned = transactions.execute { _ ->
            val updated = repository.completeIfAuthorized(payment.id, outcome, now)
            if (updated) {
                // Единственная точка постановки события в доставку (расширение для T-06).
                deliveryQueue.enqueue(eventOf(payment, outcome, now))
            }
            updated
        } == true
        if (transitioned) {
            log.atInfo()
                .addKeyValue("reference", payment.merchantReference)
                .addKeyValue("operation_id", payment.id)
                .addKeyValue("outcome", outcome)
                .log("Платёж доведён до конечного состояния")
        }
    }

    private fun eventOf(payment: PaymentRow, outcome: PaymentStatus, occurredAt: Instant) = WebhookEvent(
        eventId = UUID.randomUUID(),
        type = when (outcome) {
            PaymentStatus.SUCCESS -> WebhookEventType.PAYMENT_CONFIRMED
            PaymentStatus.FAILED -> WebhookEventType.PAYMENT_FAILED
            PaymentStatus.PENDING, PaymentStatus.AUTHORIZED ->
                error("Исход завершения платежа должен быть SUCCESS или FAILED, получен $outcome")
        },
        operationId = payment.id,
        reference = payment.merchantReference,
        amountMinor = payment.amountMinor,
        method = payment.method,
        occurredAt = occurredAt,
    )

    private companion object {
        const val SCAN_BATCH = 200
    }
}
