package com.example.operatormock.payments.api

import com.example.operatormock.operations.api.OperationResource
import com.example.operatormock.payments.ConfirmOutcome
import com.example.operatormock.payments.PaymentService
import com.example.operatormock.shared.ApiException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/** API платежей оператора: регистрация со ссылкой магазина и подтверждение покупки. */
@RestController
class PaymentController(private val service: PaymentService) {

    /** Регистрация: 201 для новой операции, 200 для повтора с той же ссылкой. */
    @PostMapping("/operator/payments")
    fun register(@RequestBody request: RegisterPaymentRequest): ResponseEntity<OperationResource> {
        val result = service.register(request)
        val status = if (result.created) HttpStatus.CREATED else HttpStatus.OK
        return ResponseEntity.status(status).body(result.payment.toOperationResource())
    }

    /** Подтверждение покупки: идемпотентно; FAILED — 409 PAYMENT_FAILED. */
    @PostMapping("/operator/payments/{reference}/confirm")
    fun confirm(@PathVariable reference: String): ResponseEntity<OperationResource> =
        when (val outcome = service.confirm(reference)) {
            is ConfirmOutcome.Operation -> ResponseEntity.ok(outcome.payment.toOperationResource())
            is ConfirmOutcome.NotFound -> throw notFound(reference)
            is ConfirmOutcome.Failed -> throw ApiException(
                status = HttpStatus.CONFLICT,
                code = "PAYMENT_FAILED",
                message = "Платёж завершился отказом, подтверждение невозможно",
                details = mapOf("reference" to reference, "status" to "FAILED"),
            )
        }

    private fun notFound(reference: String): ApiException = ApiException(
        status = HttpStatus.NOT_FOUND,
        code = "OPERATION_NOT_FOUND",
        message = "Операция не найдена",
        details = mapOf("reference" to reference),
    )
}
