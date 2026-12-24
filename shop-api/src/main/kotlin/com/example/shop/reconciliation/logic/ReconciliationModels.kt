package com.example.shop.reconciliation.logic

import java.time.Instant

/** Запуск сверки: плановый цикл или ручная проверка «Проверить сейчас» (docs/architecture.md, §8). */
enum class ReconciliationTrigger {
    SCHEDULED,
    MANUAL,
}

/** Статус записи журнала сверки. */
enum class ReconciliationRunStatus {
    RUNNING,
    DONE,
    ERROR,
}

/** Счётчики цикла сверки: просмотрено, зачислено, отказов, истекло, неизвестно. */
data class ReconciliationCounters(
    var scanned: Int = 0,
    var credited: Int = 0,
    var failed: Int = 0,
    var expired: Int = 0,
    var unknown: Int = 0,
)

/** Запись журнала сверки — модель логики, не модель хранения и не модель API. */
data class ReconciliationRunView(
    val id: Long,
    val trigger: ReconciliationTrigger,
    val status: ReconciliationRunStatus,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val scanned: Int,
    val credited: Int,
    val failed: Int,
    val expired: Int,
    val unknown: Int,
    val error: String?,
)

/** Восстановленная сверкой операция — модель логики. */
data class RestoredTopupView(
    val topupId: Long,
    val amountMinor: Long,
    val reconciliationRunId: Long,
    val creditedAt: Instant,
)

/** Итог одного планового цикла для воркера и тестов. */
data class ReconciliationCycleSummary(
    val runId: Long,
    val status: ReconciliationRunStatus,
    val counters: ReconciliationCounters,
)
