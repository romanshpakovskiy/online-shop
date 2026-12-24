package com.example.shop.topups.logic

import com.example.shop.credit.logic.OperationLookupOutcome
import com.example.shop.credit.logic.OperatorGateway
import com.example.shop.reconciliation.infrastructure.ReconciliationRepository
import com.example.shop.reconciliation.logic.ReconciliationCounters
import com.example.shop.reconciliation.logic.ReconciliationMetrics
import com.example.shop.reconciliation.logic.ReconciliationRunStatus
import com.example.shop.reconciliation.logic.ReconciliationTrigger
import com.example.shop.reconciliation.logic.TopupSyncOutcome
import com.example.shop.reconciliation.logic.TopupSyncService
import com.example.shop.reconciliation.logic.record
import com.example.shop.shared.OperatorUnavailable
import com.example.shop.shared.Outcome
import com.example.shop.shared.TopupNotFound
import com.example.shop.topups.infrastructure.TopupRepository
import com.example.shop.topups.infrastructure.TopupRow
import com.example.shop.topups.infrastructure.toView
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Ручная проверка «Проверить сейчас» (docs/architecture.md, §8, ADR-0003):
 * шаг проверки зависшего пополнения для одного пополнения покупателя с записью
 * в журнал сверки запуском MANUAL. Не чаще лимита на пополнение; сверх лимита
 * возвращается текущее состояние без обращения к оператору. Внешний вызов —
 * вне транзакции, зачисление — только через `TopupCreditor`.
 */
@Service
internal class RefreshService(
    private val topups: TopupRepository,
    private val gateway: OperatorGateway,
    private val reconciliationRepository: ReconciliationRepository,
    private val sync: TopupSyncService,
    private val rateLimiter: RefreshRateLimiter,
    private val metrics: ReconciliationMetrics,
) {

    private val log = LoggerFactory.getLogger(RefreshService::class.java)

    @Suppress("ReturnCount") // ранние выходы: не найдено, уже зачислено, лимит
    fun refresh(customerId: String, rawId: String): Outcome<TopupView> {
        val id = rawId.trim().toLongOrNull()
        val row = id?.let { topups.findByIdAndCustomer(it, customerId) }
            ?: return Outcome.Err(TopupNotFound(rawId))
        // Уже зачисленное возвращает состояние без обращения к оператору; «Не прошло»
        // проверяется как сверка — поздний успех оператора зачисляется (architecture.md, §4).
        if (row.status == TopupStatus.CREDITED) {
            return Outcome.Ok(row.toView())
        }
        if (!rateLimiter.tryAcquire(row.id, Instant.now())) {
            val current = topups.findById(row.id) ?: return Outcome.Err(TopupNotFound(rawId))
            log.atInfo()
                .addKeyValue("topup_id", row.id)
                .addKeyValue("customer_id", customerId)
                .log("Ручная проверка сверх лимита: возвращено текущее состояние")
            return Outcome.Ok(current.toView())
        }
        return runManualCheck(row)
    }

    @Suppress("ReturnCount") // ошибка оператора и гонка удаления — отдельные исходы
    private fun runManualCheck(row: TopupRow): Outcome<TopupView> {
        val runId = reconciliationRepository.insertRun(ReconciliationTrigger.MANUAL, Instant.now())
        val counters = ReconciliationCounters(scanned = 1)
        val lookup = gateway.findByReference(row.id.toString())
        if (lookup is OperationLookupOutcome.Unavailable) {
            return operatorUnavailable(row, runId, counters)
        }
        return applyLookup(row, runId, counters, lookup)
    }

    @Suppress("TooGenericExceptionCaught") // сбой закрывает запись MANUAL ошибкой и не теряет причину
    private fun applyLookup(
        row: TopupRow,
        runId: Long,
        counters: ReconciliationCounters,
        lookup: OperationLookupOutcome,
    ): Outcome<TopupView> {
        val result = try {
            // Ручная проверка не истекает свежее PENDING: покупатель ещё может оплатить
            // (истечение по возрасту — только у зависших пополнений в плановом цикле).
            sync.applyLookup(row.id, lookup, runId, allowExpire = false)
        } catch (exception: Exception) {
            val errorText = exception.message?.takeIf { it.isNotBlank() } ?: exception.javaClass.simpleName
            reconciliationRepository.finishRun(
                runId,
                ReconciliationRunStatus.ERROR,
                Instant.now(),
                counters,
                errorText,
            )
            metrics.runFinished(METRIC_ERROR)
            throw exception
        }
        return completeManualRun(row, runId, counters, result)
    }

    @Suppress("ReturnCount") // текущее пополнение или его исчезновение
    private fun completeManualRun(
        row: TopupRow,
        runId: Long,
        counters: ReconciliationCounters,
        result: TopupSyncOutcome,
    ): Outcome<TopupView> {
        counters.record(result)
        recordResult(row, runId, result)
        val current = topups.findById(row.id)
        if (current == null) {
            reconciliationRepository.finishRun(
                runId,
                ReconciliationRunStatus.ERROR,
                Instant.now(),
                counters,
                TOPUP_DISAPPEARED_TEXT,
            )
            metrics.runFinished(METRIC_ERROR)
            return Outcome.Err(TopupNotFound(row.id.toString()))
        }
        reconciliationRepository.finishRun(runId, ReconciliationRunStatus.DONE, Instant.now(), counters, error = null)
        metrics.runFinished(METRIC_DONE)
        log.atInfo()
            .addKeyValue("run_id", runId)
            .addKeyValue("topup_id", row.id)
            .addKeyValue("customer_id", row.customerId)
            .log("Ручная проверка пополнения завершена")
        return Outcome.Ok(current.toView())
    }

    private fun operatorUnavailable(
        row: TopupRow,
        runId: Long,
        counters: ReconciliationCounters,
    ): Outcome<TopupView> {
        reconciliationRepository.finishRun(
            runId,
            ReconciliationRunStatus.ERROR,
            Instant.now(),
            counters,
            OPERATOR_UNAVAILABLE_TEXT,
        )
        metrics.runFinished(METRIC_ERROR)
        log.atWarn()
            .addKeyValue("run_id", runId)
            .addKeyValue("topup_id", row.id)
            .addKeyValue("customer_id", row.customerId)
            .log("Оператор недоступен при ручной проверке пополнения")
        return Outcome.Err(OperatorUnavailable)
    }

    private fun recordResult(row: TopupRow, runId: Long, result: TopupSyncOutcome) {
        when (result) {
            is TopupSyncOutcome.Credited -> {
                metrics.credited()
                log.atInfo()
                    .addKeyValue("run_id", runId)
                    .addKeyValue("topup_id", row.id)
                    .addKeyValue("source", "RECONCILIATION")
                    .addKeyValue("amount_minor", result.amountMinor)
                    .addKeyValue("balance_after_minor", result.balanceAfterMinor)
                    .log("Пополнение зачислено ручной проверкой")
            }
            is TopupSyncOutcome.Declined -> log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", row.id)
                .addKeyValue("failure_reason", "DECLINED")
                .log("Ручная проверка пометила пополнение «Не прошло»")
            is TopupSyncOutcome.NotFound -> log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", row.id)
                .addKeyValue("failure_reason", "NOT_FOUND")
                .log("Оператор не знает операцию: пополнение помечено «Не прошло»")
            is TopupSyncOutcome.Expired -> {
                metrics.expired()
                log.atInfo()
                    .addKeyValue("run_id", runId)
                    .addKeyValue("topup_id", row.id)
                    .addKeyValue("failure_reason", "EXPIRED")
                    .log("Ручная проверка: платёж у оператора всё ещё не проведён — истёк")
            }
            is TopupSyncOutcome.PaidAtStored -> log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", row.id)
                .addKeyValue("paid_at", result.paidAt)
                .log("Ручная проверка запомнила время оплаты")
            is TopupSyncOutcome.UnknownReference -> log.atWarn()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", row.id)
                .log("Ручная проверка: ссылка оператора не соответствует пополнению")
            is TopupSyncOutcome.AlreadyCredited,
            is TopupSyncOutcome.NoChange,
            -> Unit
        }
    }

    private companion object {
        const val OPERATOR_UNAVAILABLE_TEXT = "оператор недоступен"
        const val TOPUP_DISAPPEARED_TEXT = "пополнение исчезло во время ручной проверки"
        const val METRIC_DONE = "done"
        const val METRIC_ERROR = "error"
    }
}
