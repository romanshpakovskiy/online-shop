package com.example.shop.reconciliation.logic

import com.example.shop.credit.logic.OperationLookupOutcome
import com.example.shop.credit.logic.OperationsPageOutcome
import com.example.shop.credit.logic.OperatorGateway
import com.example.shop.reconciliation.infrastructure.AdvisoryLock
import com.example.shop.reconciliation.infrastructure.ReconciliationProperties
import com.example.shop.reconciliation.infrastructure.ReconciliationRepository
import com.example.shop.reconciliation.infrastructure.ReconciliationStateRow
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/** Ключ advisory-блокировки цикла сверки в PostgreSQL (docs/architecture.md, §3.4). */
internal const val RECONCILIATION_ADVISORY_LOCK_KEY = 7_072_024_001L

/** Ожидаемый сбой цикла: оператор недоступен или его ответ противоречив. */
internal class CycleAbortedException(message: String) : Exception(message)

/**
 * Цикл сверки с оператором (docs/architecture.md, §8 и ADR-0003):
 * один цикл за раз под advisory-блокировкой, зачистка брошенных RUNNING,
 * чтение операций от водяного знака с перекрытием 5 минут, проверка зависших
 * пополнений, зачисление через `TopupCreditor` с источником RECONCILIATION.
 * Внешние HTTP-вызовы выполняются вне транзакций; каждый переход — условным UPDATE.
 */
@Service
@Suppress("TooManyFunctions") // шаги планового цикла и чтение журнала — один сервис сверки
internal class ReconciliationService(
    private val repository: ReconciliationRepository,
    private val gateway: OperatorGateway,
    private val sync: TopupSyncService,
    private val advisoryLock: AdvisoryLock,
    private val properties: ReconciliationProperties,
    private val metrics: ReconciliationMetrics,
) {

    private val log = LoggerFactory.getLogger(ReconciliationService::class.java)

    /** Плановый цикл; null — другой цикл уже держит advisory-блокировку. */
    fun runScheduledCycle(): ReconciliationCycleSummary? =
        advisoryLock.tryWithLock(RECONCILIATION_ADVISORY_LOCK_KEY) { executeCycle() }

    /** Журнал сверки: последние запуски сверху. */
    fun listRuns(limit: Int): List<ReconciliationRunView> = repository.listRuns(limit)

    /** Восстановленные сверкой операции за период; null-границы означают отсутствие ограничения. */
    fun listRestored(from: Instant?, to: Instant?): List<RestoredTopupView> =
        repository.listRestored(
            from = from ?: Instant.EPOCH,
            to = to ?: FAR_FUTURE,
        )

    @Suppress("TooGenericExceptionCaught") // сбой цикла закрывает запись ERROR и не роняет воркер
    private fun executeCycle(): ReconciliationCycleSummary {
        val startedAt = Instant.now()
        val runId = openRun(startedAt)
        val counters = ReconciliationCounters()
        val failure = try {
            val state = repository.readState()
            val updatedSince = state.watermarkUpdatedAt.minus(properties.overlap)
            scanOperations(runId, updatedSince, state, counters)
            checkStuckTopups(runId, counters)
            null
        } catch (exception: Exception) {
            exception
        }
        val finishedAt = Instant.now()
        return if (failure == null) {
            finishDone(runId, finishedAt, counters)
        } else {
            finishError(runId, finishedAt, counters, failure)
        }
    }

    private fun openRun(now: Instant): Long {
        val staleIds = repository.markStaleRunsError(
            olderThan = now.minus(properties.staleRunTimeout),
            now = now,
            error = STALE_RUN_ERROR,
        )
        if (staleIds.isNotEmpty()) {
            metrics.staleRuns(staleIds.size)
            staleIds.forEach { staleId ->
                log.atWarn()
                    .addKeyValue("run_id", staleId)
                    .addKeyValue("error", STALE_RUN_ERROR)
                    .log("Брошенный цикл сверки помечен ошибкой")
            }
        }
        val runId = repository.insertRun(ReconciliationTrigger.SCHEDULED, now)
        log.atInfo()
            .addKeyValue("run_id", runId)
            .addKeyValue("trigger", ReconciliationTrigger.SCHEDULED.name)
            .log("Цикл сверки начат")
        return runId
    }

    private fun scanOperations(
        runId: Long,
        updatedSince: Instant,
        state: ReconciliationStateRow,
        counters: ReconciliationCounters,
    ) {
        var cursor: String? = null
        val seenCursors = mutableSetOf<String>()
        var furthest: Position? = null
        do {
            val page = when (val outcome = gateway.listOperations(updatedSince, cursor, properties.operatorPageSize)) {
                OperationsPageOutcome.Unavailable -> throw CycleAbortedException(OPERATOR_UNAVAILABLE_TEXT)
                is OperationsPageOutcome.Page -> outcome
            }
            for (operation in page.items) {
                counters.scanned++
                val result = sync.applyListedOperation(operation, runId)
                recordOperationOutcome(runId, result, counters)
                furthest = furthest?.maxWith(operation.updatedAt, operation.seq)
                    ?: Position(operation.updatedAt, operation.seq)
            }
            val next = page.nextCursor?.trim()?.takeIf { it.isNotEmpty() }
            if (next != null && !seenCursors.add(next)) {
                throw CycleAbortedException("Оператор вернул повторяющийся курсор")
            }
            cursor = next
        } while (cursor != null)
        if (furthest != null) {
            advanceWatermark(runId, state, furthest)
        }
    }

    private fun advanceWatermark(runId: Long, state: ReconciliationStateRow, read: Position) {
        val current = Position(state.watermarkUpdatedAt, state.watermarkSeq)
        if (read.isAfter(current)) {
            repository.updateWatermark(read.updatedAt, read.seq)
            log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("watermark_updated_at", read.updatedAt)
                .addKeyValue("watermark_seq", read.seq)
                .log("Водяной знак сверки сдвинут")
        }
    }

    private fun checkStuckTopups(runId: Long, counters: ReconciliationCounters) {
        val threshold = Instant.now().minus(properties.stuckTopupThreshold)
        val stuck = repository.findStuckTopups(threshold, properties.stuckTopupBatchSize)
        for (topup in stuck) {
            counters.scanned++
            val lookup = gateway.findByReference(topup.id.toString())
            if (lookup is OperationLookupOutcome.Unavailable) {
                throw CycleAbortedException(OPERATOR_UNAVAILABLE_TEXT)
            }
            val result = sync.applyLookup(topup.id, lookup, runId)
            recordOperationOutcome(runId, result, counters)
        }
    }

    private fun finishError(
        runId: Long,
        finishedAt: Instant,
        counters: ReconciliationCounters,
        failure: Exception,
    ): ReconciliationCycleSummary {
        val errorText = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
        repository.finishRun(runId, ReconciliationRunStatus.ERROR, finishedAt, counters, errorText)
        metrics.runFinished(METRIC_ERROR)
        log.atError()
            .addKeyValue("run_id", runId)
            .addKeyValue("scanned", counters.scanned)
            .addKeyValue("credited", counters.credited)
            .setCause(failure)
            .log("Цикл сверки завершён с ошибкой")
        return ReconciliationCycleSummary(runId, ReconciliationRunStatus.ERROR, counters)
    }

    private fun finishDone(
        runId: Long,
        finishedAt: Instant,
        counters: ReconciliationCounters,
    ): ReconciliationCycleSummary {
        repository.finishRun(runId, ReconciliationRunStatus.DONE, finishedAt, counters, error = null)
        metrics.runFinished(METRIC_DONE)
        log.atInfo()
            .addKeyValue("run_id", runId)
            .addKeyValue("scanned", counters.scanned)
            .addKeyValue("credited", counters.credited)
            .addKeyValue("failed", counters.failed)
            .addKeyValue("expired", counters.expired)
            .addKeyValue("unknown", counters.unknown)
            .log("Цикл сверки завершён")
        return ReconciliationCycleSummary(runId, ReconciliationRunStatus.DONE, counters)
    }

    private fun recordOperationOutcome(
        runId: Long,
        result: TopupSyncOutcome,
        counters: ReconciliationCounters,
    ) {
        counters.record(result)
        when (result) {
            is TopupSyncOutcome.Credited -> {
                metrics.credited()
                log.atInfo()
                    .addKeyValue("run_id", runId)
                    .addKeyValue("topup_id", result.topupId)
                    .addKeyValue("source", "RECONCILIATION")
                    .addKeyValue("amount_minor", result.amountMinor)
                    .addKeyValue("balance_after_minor", result.balanceAfterMinor)
                    .log("Пополнение зачислено сверкой")
            }
            is TopupSyncOutcome.Declined -> log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", result.topupId)
                .addKeyValue("failure_reason", "DECLINED")
                .log("Сверка пометила пополнение «Не прошло»")
            is TopupSyncOutcome.NotFound -> log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", result.topupId)
                .addKeyValue("failure_reason", "NOT_FOUND")
                .log("Оператор не знает операцию: пополнение помечено «Не прошло»")
            is TopupSyncOutcome.Expired -> {
                metrics.expired()
                log.atInfo()
                    .addKeyValue("run_id", runId)
                    .addKeyValue("topup_id", result.topupId)
                    .addKeyValue("failure_reason", "EXPIRED")
                    .log("Пополнение истекло: оператор всё ещё не провёл платёж")
            }
            is TopupSyncOutcome.PaidAtStored -> log.atInfo()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", result.topupId)
                .addKeyValue("paid_at", result.paidAt)
                .log("Сверка запомнила время оплаты пополнения")
            is TopupSyncOutcome.UnknownReference -> log.atWarn()
                .addKeyValue("run_id", runId)
                .addKeyValue("topup_id", result.reference)
                .log("Операция оператора по ссылке, неизвестной магазину")
            is TopupSyncOutcome.AlreadyCredited,
            is TopupSyncOutcome.NoChange,
            -> Unit
        }
    }

    /** Позиция водяного знака: пара `(updated_at, seq)` из API оператора. */
    private data class Position(val updatedAt: Instant, val seq: Long) {
        fun isAfter(other: Position): Boolean =
            updatedAt > other.updatedAt || (updatedAt == other.updatedAt && seq > other.seq)

        fun maxWith(otherUpdatedAt: Instant, otherSeq: Long): Position {
            val other = Position(otherUpdatedAt, otherSeq)
            return if (other.isAfter(this)) other else this
        }
    }

    private companion object {
        const val STALE_RUN_ERROR = "прерван перезапуском"
        const val OPERATOR_UNAVAILABLE_TEXT = "оператор недоступен"
        const val METRIC_DONE = "done"
        const val METRIC_ERROR = "error"
        val FAR_FUTURE: Instant = Instant.parse("9999-12-31T23:59:59Z")
    }
}
