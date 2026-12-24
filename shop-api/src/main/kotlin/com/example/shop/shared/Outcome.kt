package com.example.shop.shared

/**
 * Результат бизнес-операции: значение или ожидаемая ошибка. Ожидаемые ошибки возвращаются
 * значением, а не исключением: путь ошибки виден в типе, обработка — `when` без `else`.
 */
sealed interface Outcome<out T> {
    /** Успешный результат операции. */
    data class Ok<T>(val value: T) : Outcome<T>

    /** Ожидаемая ошибка операции. */
    data class Err(val error: ShopError) : Outcome<Nothing>
}
