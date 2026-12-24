package com.example.shop.shared

import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode

/**
 * Ожидаемая ошибка бизнеса — запечатанный результат: стабильный код, HTTP-статус и текст,
 * безопасный для клиента (docs/architecture.md, §10). Наружу уходит единая форма
 * `{code, message, details}` — см. [toErrorBody]. Неожиданные ошибки идут мимо — их
 * переводит в `INTERNAL_ERROR` [ApiExceptionHandler], один раз логируя.
 */
sealed interface ShopError {
    /** Стабильный код ошибки: на него смотрят интерфейс и тесты. */
    val code: String

    /** HTTP-статус ответа. */
    val status: HttpStatusCode

    /** Сообщение для клиента без внутренних подробностей и стеков. */
    val message: String

    /** Детали ошибки, например `missing_minor`; может отсутствовать. */
    val details: Map<String, Any?>? get() = null
}

/** Заголовок `X-Customer-Id` не передан или пуст — демо-авторизация не выбрана. */
data object CustomerHeaderRequired : ShopError {
    override val code: String = "CUSTOMER_HEADER_REQUIRED"
    override val status: HttpStatusCode = HttpStatus.BAD_REQUEST
    override val message: String = "Не передан заголовок X-Customer-Id."
}

/** Покупатель из заголовка `X-Customer-Id` не найден. */
data class CustomerNotFound(val customerId: String) : ShopError {
    override val code: String = "CUSTOMER_NOT_FOUND"
    override val status: HttpStatusCode = HttpStatus.NOT_FOUND
    override val message: String = "Покупатель не найден."
    override val details: Map<String, Any?> = mapOf("customer_id" to customerId)
}

/** Сумма пополнения вне диапазона $5…$2 000 (docs/architecture.md, §10). */
data class AmountOutOfRange(val amountMinor: Long) : ShopError {
    override val code: String = "AMOUNT_OUT_OF_RANGE"
    override val status: HttpStatusCode = HttpStatusCode.valueOf(422)
    override val message: String = "Сумма пополнения должна быть от $5,00 до $2 000,00."
    override val details: Map<String, Any?> = mapOf(
        "amount_minor" to amountMinor,
        "min_minor" to MIN_TOPUP_AMOUNT_MINOR,
        "max_minor" to MAX_TOPUP_AMOUNT_MINOR,
    )
}

/** Неожиданная ошибка: наружу уходит только общий текст, подробности остаются в журнале. */
data object InternalError : ShopError {
    override val code: String = "INTERNAL_ERROR"
    override val status: HttpStatusCode = HttpStatus.INTERNAL_SERVER_ERROR
    override val message: String = "Внутренняя ошибка сервиса. Повторите запрос позже."
}
