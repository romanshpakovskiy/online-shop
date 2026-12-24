package com.example.operatormock.shared

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.resource.NoResourceFoundException

/** Единая точка преобразования ошибок в форму {code, message, details}. */
@RestControllerAdvice
class ApiErrorAdvice {

    private val log = LoggerFactory.getLogger(ApiErrorAdvice::class.java)

    @ExceptionHandler(ApiException::class)
    fun handleApiException(exception: ApiException): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(exception.status)
            .body(ApiErrorResponse(exception.code, exception.message, exception.details))

    /** Тело запроса не читается: подробности Jackson остаются в журнале, наружу — стабильный код. */
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadableBody(exception: HttpMessageNotReadableException): ResponseEntity<ApiErrorResponse> {
        log.atWarn().setCause(exception).log("Тело запроса не читается")
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(
                ApiErrorResponse(
                    code = "INVALID_REQUEST",
                    message = "Тело запроса не читается",
                    details = mapOf("body" to "не читается"),
                ),
            )
    }

    /** Параметр запроса неверного типа, например limit=abc — это ошибка клиента, не 500. */
    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(exception: MethodArgumentTypeMismatchException): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(
                ApiErrorResponse(
                    code = "INVALID_REQUEST",
                    message = "Параметр запроса неверного типа",
                    details = mapOf("parameter" to exception.name, "value" to exception.value),
                ),
            )

    /** Путь не существует: своя форма ответа вместо 500 от общего обработчика. */
    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNoResource(request: HttpServletRequest): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(
                ApiErrorResponse(
                    code = "NOT_FOUND",
                    message = "Путь не найден",
                    details = mapOf("path" to request.requestURI),
                ),
            )

    /** Метод не поддерживается для существующего пути. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun handleMethodNotSupported(exception: HttpRequestMethodNotSupportedException): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(HttpStatus.METHOD_NOT_ALLOWED)
            .body(
                ApiErrorResponse(
                    code = "METHOD_NOT_ALLOWED",
                    message = "Метод не поддерживается для этого пути",
                    details = mapOf("method" to exception.method),
                ),
            )

    /** Непредвиденная ошибка: наружу — стабильный код без деталей и стеков. */
    @ExceptionHandler(Exception::class)
    fun handleUnexpected(exception: Exception): ResponseEntity<ApiErrorResponse> {
        // Ошибка преобразована в ответ, а не проброшена дальше — логируем её здесь один раз.
        log.atError().setCause(exception).log("Непредвиденная ошибка запроса")
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(
                ApiErrorResponse(
                    code = "INTERNAL_ERROR",
                    message = "Внутренняя ошибка",
                    details = emptyMap(),
                ),
            )
    }
}
