package com.example.shop.shared

import org.springframework.http.ResponseEntity

/**
 * Тело ошибки в форме контракта API (`web/src/api/types.ts`, `ApiErrorBody`).
 * Ключи деталей — уже snake_case: стратегия именования Jackson на ключи map не действует.
 */
fun ShopError.toErrorBody(): ApiErrorBody = ApiErrorBody(code = code, message = message, details = details)

/** Единое место превращения ожидаемой ошибки в ответ API. */
fun ShopError.toResponseEntity(): ResponseEntity<ApiErrorBody> =
    ResponseEntity.status(status).body(toErrorBody())

/** Единая форма тела ошибки API: поля и имена из `web/src/api/types.ts`, лишних нет. */
data class ApiErrorBody(
    val code: String,
    val message: String,
    val details: Map<String, Any?>? = null,
)
