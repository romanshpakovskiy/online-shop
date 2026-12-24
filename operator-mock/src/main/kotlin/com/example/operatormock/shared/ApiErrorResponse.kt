package com.example.operatormock.shared

/** Форма ошибки наружу: {code, message, details} со стабильным кодом. */
data class ApiErrorResponse(
    val code: String,
    val message: String,
    val details: Map<String, Any?>,
)
