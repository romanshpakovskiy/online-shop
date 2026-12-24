package com.example.shop.payments.api

import com.example.shop.account.api.CUSTOMER_ID_HEADER
import com.example.shop.orders.api.toJson
import com.example.shop.payments.logic.PaidOrderResult
import com.example.shop.payments.logic.PaymentService
import com.example.shop.shared.CustomerHeaderRequired
import com.example.shop.shared.IdempotencyKeyRequired
import com.example.shop.shared.Outcome
import com.example.shop.shared.toResponseEntity
import com.example.shop.topups.api.IDEMPOTENCY_KEY_HEADER
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

/** API оплаты заказа с внутреннего баланса (docs/architecture.md, §10). */
@RestController
internal class OrderPaymentController(private val paymentService: PaymentService) {

    /**
     * `POST /api/orders/{id}/payment` + `Idempotency-Key`: 201 новый успех, 200 повтор ключа,
     * 409 `INSUFFICIENT_FUNDS` с `missing_minor` или 409 `ORDER_ALREADY_PAID`.
     */
    @PostMapping("/api/orders/{id}/payment")
    fun pay(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) idempotencyKeyHeader: String?,
        @PathVariable id: String,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        val idempotencyKey = idempotencyKeyHeader?.trim().orEmpty()
        return when {
            customerId.isEmpty() -> CustomerHeaderRequired.toResponseEntity()
            idempotencyKey.isEmpty() -> IdempotencyKeyRequired.toResponseEntity()
            else -> respond(paymentService.pay(customerId, id, idempotencyKey))
        }
    }

    private fun respond(outcome: Outcome<PaidOrderResult>): ResponseEntity<*> =
        when (outcome) {
            is Outcome.Ok -> {
                val status = if (outcome.value.created) HttpStatus.CREATED else HttpStatus.OK
                ResponseEntity.status(status).body(outcome.value.order.toJson())
            }
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
}
