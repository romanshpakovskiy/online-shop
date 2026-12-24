package com.example.operatormock.shared

import org.springframework.http.HttpStatus

/**
 * Ожидаемая ошибка API: HTTP-статус, стабильный код и детали.
 * Наружу уходит только {code, message, details}, без стеков (AGENTS.md «Ошибки»);
 * причина сохраняется для журнала сервера.
 */
class ApiException(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    val details: Map<String, Any?> = emptyMap(),
    cause: Throwable? = null,
) : RuntimeException(message, cause)
