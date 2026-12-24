package com.example.shop.credit.logic

import java.time.Instant

/** Исход регистрации платежа у оператора. */
sealed interface RegisterOutcome {
    /** Оператор знает платёж по ссылке; идентификатор операции — строка. */
    data class Registered(val operationId: String) : RegisterOutcome

    /** Оператор недоступен или ответил ошибкой — повтор с той же ссылкой безопасен. */
    data object Unavailable : RegisterOutcome
}

/** Исход подтверждения оплаты у оператора. */
sealed interface ConfirmOutcome {
    /** Оператор подтвердил оплату; время оплаты — из операции, если оператор его вернул. */
    data class Confirmed(val authorizedAt: Instant?) : ConfirmOutcome

    /** Оператор не знает платёж по ссылке (404). */
    data object NotFound : ConfirmOutcome

    /** Оператор сообщил, что платёж завершился отказом (409 PAYMENT_FAILED). */
    data object PaymentFailed : ConfirmOutcome

    /** Оператор недоступен или ответил ошибкой — повтор безопасен. */
    data object Unavailable : ConfirmOutcome
}

/** Состояние операции в API оператора (docs/architecture.md, §9). */
enum class OperatorOperationStatus {
    PENDING,
    AUTHORIZED,
    SUCCESS,
    FAILED,
}

/** Операция оператора — модель логики: ссылка на пополнение магазина и состояние. */
data class OperatorOperation(
    val operationId: String,
    val reference: String,
    val amountMinor: Long,
    val method: String,
    val status: OperatorOperationStatus,
    val seq: Long,
    val createdAt: Instant,
    val authorizedAt: Instant?,
    val completedAt: Instant?,
    val updatedAt: Instant,
)

/** Исход страницы списка операций, изменённых после момента. */
sealed interface OperationsPageOutcome {
    /** Страница операций по возрастанию `(updated_at, seq)` и курсор следующей. */
    data class Page(val items: List<OperatorOperation>, val nextCursor: String?) : OperationsPageOutcome

    /** Оператор недоступен или вернул нечитаемый ответ — цикл сверки прерывается. */
    data object Unavailable : OperationsPageOutcome
}

/** Исход поиска одной операции по ссылке магазина. */
sealed interface OperationLookupOutcome {
    /** Операция найдена. */
    data class Found(val operation: OperatorOperation) : OperationLookupOutcome

    /** Оператор не знает операции по ссылке (404) — платежа не было. */
    data object NotFound : OperationLookupOutcome

    /** Оператор недоступен или вернул ошибку. */
    data object Unavailable : OperationLookupOutcome
}

/**
 * Единственный интерфейс к платёжному оператору (docs/architecture.md, §2).
 * Реальный оператор заменяет реализацию настройкой, не затрагивая балансы и сверку.
 * Вызовы всегда выполняются вне транзакции базы магазина.
 */
internal interface OperatorGateway {
    /** Регистрация платежа со ссылкой магазина (id пополнения); идемпотентна у оператора. */
    fun register(reference: String, amountMinor: Long, method: String): RegisterOutcome

    /** Подтверждение оплаты покупателем; идемпотентно. */
    fun confirm(reference: String): ConfirmOutcome

    /** Страница операций, изменённых не раньше `updatedSince`, с курсором `(updated_at, seq)`. */
    fun listOperations(updatedSince: Instant, cursor: String?, limit: Int): OperationsPageOutcome

    /** Одна операция по ссылке магазина; 404 — операции нет. */
    fun findByReference(reference: String): OperationLookupOutcome
}
