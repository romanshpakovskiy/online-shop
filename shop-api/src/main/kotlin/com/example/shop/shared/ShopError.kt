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

/** Непереданный или пустой заголовок `Idempotency-Key` на создании пополнения. */
data object IdempotencyKeyRequired : ShopError {
    override val code: String = "IDEMPOTENCY_KEY_REQUIRED"
    override val status: HttpStatusCode = HttpStatus.BAD_REQUEST
    override val message: String = "Не передан заголовок Idempotency-Key."
}

/** Тот же ключ идемпотентности использован с другой суммой или способом оплаты. */
data object IdempotencyKeyReused : ShopError {
    override val code: String = "IDEMPOTENCY_KEY_REUSED"
    override val status: HttpStatusCode = HttpStatus.CONFLICT
    override val message: String = "Ключ идемпотентности уже использован с другими параметрами пополнения."
}

/** Тело запроса не читается или в нём не хватает обязательного поля. */
data class InvalidRequest(val field: String? = null) : ShopError {
    override val code: String = "INVALID_REQUEST"
    override val status: HttpStatusCode = HttpStatus.BAD_REQUEST
    override val message: String = "Некорректный запрос."
    override val details: Map<String, Any?>? = field?.let { mapOf("field" to it) }
}

/** Тело запроса не разбирается как JSON. */
data object MalformedRequestBody : ShopError {
    override val code: String = "INVALID_REQUEST"
    override val status: HttpStatusCode = HttpStatus.BAD_REQUEST
    override val message: String = "Тело запроса не читается."
    override val details: Map<String, Any?> = mapOf("body" to "не читается")
}

/** Способ оплаты вне APPLE_PAY, GOOGLE_PAY, CARD. */
data class InvalidPaymentMethod(val method: String) : ShopError {
    override val code: String = "INVALID_METHOD"
    override val status: HttpStatusCode = HttpStatus.BAD_REQUEST
    override val message: String = "Способ оплаты не поддерживается."
    override val details: Map<String, Any?> = mapOf(
        "method" to method,
        "allowed" to listOf("APPLE_PAY", "GOOGLE_PAY", "CARD"),
    )
}

/** Платёжный оператор не ответил или ответил ошибкой — повтор безопасен. */
data object OperatorUnavailable : ShopError {
    override val code: String = "OPERATOR_UNAVAILABLE"
    override val status: HttpStatusCode = HttpStatus.SERVICE_UNAVAILABLE
    override val message: String = "Платёжный оператор недоступен. Повторите запрос позже."
}

/** Пополнение не найдено или принадлежит другому покупателю. */
data class TopupNotFound(val topupId: String) : ShopError {
    override val code: String = "TOPUP_NOT_FOUND"
    override val status: HttpStatusCode = HttpStatus.NOT_FOUND
    override val message: String = "Пополнение не найдено."
    override val details: Map<String, Any?> = mapOf("topup_id" to topupId)
}

/** Пополнение уже в конечном статусе: подтверждение не имеет смысла. */
data class TopupAlreadyCompleted(val topupStatus: String) : ShopError {
    override val code: String = "TOPUP_ALREADY_COMPLETED"
    override val status: HttpStatusCode = HttpStatus.CONFLICT
    override val message: String = "Пополнение уже завершено."
    override val details: Map<String, Any?> = mapOf("status" to topupStatus)
}

/** Товар каталога не найден. */
data class ProductNotFound(val productId: String) : ShopError {
    override val code: String = "PRODUCT_NOT_FOUND"
    override val status: HttpStatusCode = HttpStatus.NOT_FOUND
    override val message: String = "Товар не найден."
    override val details: Map<String, Any?> = mapOf("product_id" to productId)
}

/** Заказ не найден или принадлежит другому покупателю. */
data class OrderNotFound(val orderId: String) : ShopError {
    override val code: String = "ORDER_NOT_FOUND"
    override val status: HttpStatusCode = HttpStatus.NOT_FOUND
    override val message: String = "Заказ не найден."
    override val details: Map<String, Any?> = mapOf("order_id" to orderId)
}

/** Заказ уже оплачен: повтор с другим ключом не списывает деньги. */
data class OrderAlreadyPaid(val orderId: String) : ShopError {
    override val code: String = "ORDER_ALREADY_PAID"
    override val status: HttpStatusCode = HttpStatus.CONFLICT
    override val message: String = "Заказ уже оплачен."
    override val details: Map<String, Any?> = mapOf("order_id" to orderId)
}

/**
 * Недостаточно средств для оплаты заказа (AC-11): `missing_minor` — стоимость заказа
 * минус доступный баланс; пополнения в обработке доступными не считаются.
 */
data class InsufficientFunds(
    val orderId: String,
    val missingMinor: Long,
    val availableMinor: Long,
    val totalMinor: Long,
) : ShopError {
    override val code: String = "INSUFFICIENT_FUNDS"
    override val status: HttpStatusCode = HttpStatus.CONFLICT
    override val message: String = "Недостаточно средств."
    override val details: Map<String, Any?> = mapOf(
        "order_id" to orderId,
        "missing_minor" to missingMinor,
        "available_minor" to availableMinor,
        "total_minor" to totalMinor,
    )
}

/** Тот же ключ идемпотентности использован для оплаты другого заказа. */
data object OrderIdempotencyKeyReused : ShopError {
    override val code: String = "IDEMPOTENCY_KEY_REUSED"
    override val status: HttpStatusCode = HttpStatus.CONFLICT
    override val message: String = "Ключ идемпотентности уже использован с другим заказом."
}

/** Подпись `X-Operator-Signature` отсутствует или не сходится с телом. */
data object WebhookSignatureInvalid : ShopError {
    override val code: String = "INVALID_SIGNATURE"
    override val status: HttpStatusCode = HttpStatus.UNAUTHORIZED
    override val message: String = "Неверная подпись вебхука."
}

/** Тело вебхука больше допустимого предела: читаем не больше лимита до проверки подписи. */
data object WebhookPayloadTooLarge : ShopError {
    override val code: String = "WEBHOOK_TOO_LARGE"
    override val status: HttpStatusCode = HttpStatus.PAYLOAD_TOO_LARGE
    override val message: String = "Тело вебхука слишком большое."
}

/** Неожиданная ошибка: наружу уходит только общий текст, подробности остаются в журнале. */
data object InternalError : ShopError {
    override val code: String = "INTERNAL_ERROR"
    override val status: HttpStatusCode = HttpStatus.INTERNAL_SERVER_ERROR
    override val message: String = "Внутренняя ошибка сервиса. Повторите запрос позже."
}
