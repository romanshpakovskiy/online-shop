package com.example.operatormock.payments.api

import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.annotation.JsonNaming

/**
 * Тело регистрации платежа: {"reference","amount_minor","method"}.
 * Поля nullable: отсутствующие и неверные значения даёт стабильный
 * INVALID_REQUEST, а не 500 привязки Jackson.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class RegisterPaymentRequest(
    val reference: String? = null,
    val amountMinor: Long? = null,
    val method: String? = null,
)
