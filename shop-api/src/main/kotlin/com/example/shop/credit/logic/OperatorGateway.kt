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
}
