package com.example.shop.shared

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * Единый обработчик неожиданных ошибок API: наружу всегда `{code, message, details}`
 * со стабильным кодом, стеки и внутренние сообщения остаются в журнале. Ожидаемые ошибки
 * сюда не попадают — они возвращаются как [Outcome.Err] и переводятся в ответ в контроллере.
 */
@RestControllerAdvice
internal class ApiExceptionHandler {

    private val log = LoggerFactory.getLogger(ApiExceptionHandler::class.java)

    /**
     * Неожиданная ошибка: логируется один раз — здесь, вместе со стеком; наружу уходит
     * только общий текст [InternalError]. Бросавший код ничего не логирует и не пробрасывает.
     */
    @ExceptionHandler(Exception::class)
    fun onUnexpected(request: HttpServletRequest, ex: Exception): ResponseEntity<ApiErrorBody> {
        log.atError()
            .addKeyValue("method", request.method)
            .addKeyValue("path", request.requestURI)
            .addKeyValue("exception", ex::class.java.name)
            .setCause(ex)
            .log("Неожиданная ошибка обработки запроса")
        return InternalError.toResponseEntity()
    }

    /** Путь не существует: своя форма ответа вместо 500 от общего обработчика. */
    @ExceptionHandler(NoResourceFoundException::class)
    fun onNoResource(request: HttpServletRequest): ResponseEntity<ApiErrorBody> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(
            ApiErrorBody(
                code = "NOT_FOUND",
                message = "Путь не найден.",
                details = mapOf("path" to request.requestURI),
            ),
        )

    /** Метод не поддерживается для существующего пути. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun onMethodNotSupported(
        request: HttpServletRequest,
        ex: HttpRequestMethodNotSupportedException,
    ): ResponseEntity<ApiErrorBody> = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(
        ApiErrorBody(
            code = "METHOD_NOT_ALLOWED",
            message = "Метод не поддерживается для этого пути.",
            details = mapOf("method" to ex.method, "path" to request.requestURI),
        ),
    )
}
