package com.example.shop.shared

/** Нижняя граница суммы пополнения: $5,00 в минорных единицах. */
const val MIN_TOPUP_AMOUNT_MINOR = 500L

/** Верхняя граница суммы пополнения: $2 000,00 в минорных единицах. */
const val MAX_TOPUP_AMOUNT_MINOR = 200_000L

/**
 * Проверка суммы пополнения: значение в границах или ожидаемая ошибка `AMOUNT_OUT_OF_RANGE`.
 * Общая функция: создание пополнения, сверка и интерфейс опираются на одни и те же границы.
 */
fun validateTopupAmount(amountMinor: Long): Outcome<Long> =
    if (amountMinor in MIN_TOPUP_AMOUNT_MINOR..MAX_TOPUP_AMOUNT_MINOR) {
        Outcome.Ok(amountMinor)
    } else {
        Outcome.Err(AmountOutOfRange(amountMinor))
    }
