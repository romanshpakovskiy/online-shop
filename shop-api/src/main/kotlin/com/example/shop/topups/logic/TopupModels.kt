package com.example.shop.topups.logic

import java.time.Instant

/** Способ оплаты пополнения — значения контракта `web/src/api/types.ts` (`PaymentMethod`). */
enum class TopupMethod {
    APPLE_PAY,
    GOOGLE_PAY,
    CARD,
    ;

    companion object {
        /** Разбор значения из запроса; неизвестное значение — null (ошибку формирует API). */
        fun fromWire(raw: String): TopupMethod? = entries.firstOrNull { it.name == raw }
    }
}

/** Статус пополнения (docs/architecture.md, §4). */
enum class TopupStatus {
    PROCESSING,
    CREDITED,
    FAILED,
}

/** Источник зачисления: вебхук оператора или сверка. */
enum class TopupSource {
    WEBHOOK,
    RECONCILIATION,
}

/** Причина отказа пополнения. */
enum class TopupFailureReason {
    DECLINED,
    EXPIRED,
    NOT_FOUND,
}

/** Пополнение — модель логики: не модель хранения и не модель API. */
data class TopupView(
    val id: Long,
    val customerId: String,
    val amountMinor: Long,
    val method: TopupMethod,
    val status: TopupStatus,
    val source: TopupSource?,
    val failureReason: TopupFailureReason?,
    val reconciliationRunId: Long?,
    val createdAt: Instant,
    val paidAt: Instant?,
    val creditedAt: Instant?,
    val failedAt: Instant?,
)

/** Проверенная команда создания пополнения; значения уже нормализованы на границе API. */
data class CreateTopupCommand(
    val customerId: String,
    val idempotencyKey: String,
    val amountMinor: Long,
    val method: TopupMethod,
)

/** Результат создания: пополнение и признак новой записи (201 против 200 при повторе ключа). */
data class CreateTopupResult(
    val topup: TopupView,
    val created: Boolean,
)
