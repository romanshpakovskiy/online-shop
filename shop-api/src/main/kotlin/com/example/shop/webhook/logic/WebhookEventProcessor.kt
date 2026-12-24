package com.example.shop.webhook.logic

import com.example.shop.credit.logic.CreditResult
import com.example.shop.credit.logic.TopupCreditor
import com.example.shop.topups.infrastructure.TopupRepository
import com.example.shop.topups.logic.TopupFailureReason
import com.example.shop.topups.logic.TopupSource
import com.example.shop.topups.logic.TopupStatus
import com.example.shop.webhook.infrastructure.WebhookEventRow
import com.example.shop.webhook.infrastructure.WebhookInboxRepository
import com.example.shop.webhook.infrastructure.WebhookWorkerProperties
import io.micrometer.core.instrument.MeterRegistry
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** Исход обработки события для записи в inbox. */
internal enum class ProcessResult(val wireValue: String, val metricTag: String) {
    OK("OK", "ok"),
    UNKNOWN("UNKNOWN", "unknown"),
}

/**
 * Обработка одного события из inbox в одной транзакции (docs/architecture.md, §7):
 * изменения данных и `processed_at` фиксируются вместе; откат оставляет событие
 * в очереди для повтора. Внешних вызовов здесь нет — только база магазина.
 */
@Component
internal class WebhookEventProcessor(
    private val inbox: WebhookInboxRepository,
    private val topups: TopupRepository,
    private val creditor: TopupCreditor,
    private val properties: WebhookWorkerProperties,
    private val transactions: TransactionTemplate,
    private val meterRegistry: MeterRegistry,
) {

    private val log = LoggerFactory.getLogger(WebhookEventProcessor::class.java)

    /**
     * Забирает ближайшее готовое событие и обрабатывает его. Возвращает false, если очередь
     * пуста. Ошибка обработки откатывает транзакцию события и записывает попытку отдельно.
     */
    @Suppress("TooGenericExceptionCaught") // любая ошибка обработки — откат и повтор, а не потеря события
    fun processNext(): Boolean {
        var locked: WebhookEventRow? = null
        var result: ProcessResult? = null
        try {
            transactions.executeWithoutResult { _ ->
                val row = inbox.lockNextDue(Instant.now())
                if (row != null) {
                    locked = row
                    val outcome = handle(row)
                    inbox.markProcessed(row.id, outcome.wireValue, Instant.now())
                    result = outcome
                }
            }
        } catch (exception: Exception) {
            val failedRow = locked ?: throw exception
            recordFailure(failedRow, exception)
        }
        val processedRow = locked ?: return false
        result?.let { outcome ->
            meterRegistry.counter(METRIC_NAME, "result", outcome.metricTag).increment()
            log.atInfo()
                .addKeyValue("event_id", processedRow.operatorEventId)
                .addKeyValue("topup_id", processedRow.reference)
                .addKeyValue("result", outcome.wireValue)
                .log("Событие вебхука обработано")
        }
        return true
    }

    private fun handle(row: WebhookEventRow): ProcessResult {
        val topupId = row.reference.toLongOrNull()
        val topup = topupId?.let { topups.findById(it) }
        if (topupId == null || topup == null) {
            return unknownReference(row)
        }
        return when (row.eventType) {
            WebhookEventTypes.PAYMENT_CONFIRMED -> handleConfirmed(row, topupId)
            WebhookEventTypes.PAYMENT_FAILED -> handleFailed(row, topupId)
            else -> unknownReference(row)
        }
    }

    private fun unknownReference(row: WebhookEventRow): ProcessResult {
        log.atWarn()
            .addKeyValue("event_id", row.operatorEventId)
            .addKeyValue("reference", row.reference)
            .addKeyValue("event_type", row.eventType)
            .log("Вебхук по операции, неизвестной магазину")
        return ProcessResult.UNKNOWN
    }

    private fun handleConfirmed(row: WebhookEventRow, topupId: Long): ProcessResult =
        when (val credit = creditor.credit(topupId, TopupSource.WEBHOOK, reconciliationRunId = null)) {
            is CreditResult.Credited -> {
                log.atInfo()
                    .addKeyValue("topup_id", topupId)
                    .addKeyValue("event_id", row.operatorEventId)
                    .addKeyValue("source", TopupSource.WEBHOOK.name)
                    .addKeyValue("amount_minor", credit.amountMinor)
                    .addKeyValue("balance_after_minor", credit.balanceAfterMinor)
                    .log("Пополнение зачислено по вебхуку")
                ProcessResult.OK
            }
            CreditResult.AlreadyCredited -> {
                log.atInfo()
                    .addKeyValue("topup_id", topupId)
                    .addKeyValue("event_id", row.operatorEventId)
                    .log("Повторный вебхук по уже зачисленному пополнению")
                ProcessResult.OK
            }
            CreditResult.NotFound -> unknownReference(row)
        }

    private fun handleFailed(row: WebhookEventRow, topupId: Long): ProcessResult {
        val changed = topups.markFailedIfProcessing(topupId, TopupFailureReason.DECLINED, Instant.now())
        if (changed) {
            log.atInfo()
                .addKeyValue("topup_id", topupId)
                .addKeyValue("event_id", row.operatorEventId)
                .addKeyValue("failure_reason", TopupFailureReason.DECLINED.name)
                .log("Пополнение помечено «Не прошло»")
        } else {
            val status = topups.findById(topupId)?.status
            if (status == TopupStatus.CREDITED) {
                log.atWarn()
                    .addKeyValue("topup_id", topupId)
                    .addKeyValue("event_id", row.operatorEventId)
                    .log("Отказ оператора по уже зачисленному пополнению — без изменений")
            } else {
                log.atInfo()
                    .addKeyValue("topup_id", topupId)
                    .addKeyValue("event_id", row.operatorEventId)
                    .addKeyValue("status", status?.name)
                    .log("Отказ оператора без изменений")
            }
        }
        return ProcessResult.OK
    }

    @Suppress("TooGenericExceptionCaught") // ошибка обработки уже поймана; фиксируем попытку и причину
    private fun recordFailure(row: WebhookEventRow, exception: Exception) {
        val attempt = row.attempts + 1
        val delay = properties.retryDelayFor(attempt)
        val now = Instant.now()
        val mark = inbox.recordFailure(row.id, row.attempts, now.plus(delay), properties.maxAttempts)
        if (mark == null) {
            log.atWarn()
                .addKeyValue("event_id", row.operatorEventId)
                .addKeyValue("topup_id", row.reference)
                .setCause(exception)
                .log("Неудачная попытка обработки вебхука, событие уже закрыто")
            return
        }
        when (mark.status) {
            DEAD_STATUS -> {
                meterRegistry.counter(METRIC_NAME, "result", DEAD_METRIC).increment()
                log.atError()
                    .addKeyValue("event_id", row.operatorEventId)
                    .addKeyValue("topup_id", row.reference)
                    .addKeyValue("attempts", mark.attempts)
                    .setCause(exception)
                    .log("Вебхук помечен DEAD после исчерпания попыток")
            }
            else -> {
                log.atWarn()
                    .addKeyValue("event_id", row.operatorEventId)
                    .addKeyValue("topup_id", row.reference)
                    .addKeyValue("attempt", mark.attempts)
                    .addKeyValue("retry_in_ms", delay.toMillis())
                    .setCause(exception)
                    .log("Неудачная попытка обработки вебхука, запланирован повтор")
            }
        }
    }

    private companion object {
        const val METRIC_NAME = "webhook_processed_total"
        const val DEAD_METRIC = "dead"
        const val DEAD_STATUS = "DEAD"
    }
}
