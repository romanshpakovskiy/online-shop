package com.example.shop.orders.api

import com.example.shop.account.api.CUSTOMER_ID_HEADER
import com.example.shop.orders.logic.OrderService
import com.example.shop.shared.CustomerHeaderRequired
import com.example.shop.shared.Outcome
import com.example.shop.shared.toResponseEntity
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

/** API заказов покупателя (docs/architecture.md, §10). */
@RestController
internal class OrderController(private val orderService: OrderService) {

    /** `POST /api/orders`: оформить неоплаченный заказ из товара каталога. */
    @PostMapping("/api/orders")
    fun create(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @RequestBody(required = false) request: CreateOrderRequest?,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = orderService.createFromProduct(customerId, request?.productId)) {
            is Outcome.Ok -> ResponseEntity.status(HttpStatus.CREATED).body(outcome.value.toJson())
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
    }

    /** `GET /api/orders`: заказы выбранного покупателя, новые сверху. */
    @GetMapping("/api/orders")
    fun list(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = orderService.listForCustomer(customerId)) {
            is Outcome.Ok -> ResponseEntity.ok(outcome.value.map { it.toJson() })
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
    }

    /** `GET /api/orders/{id}`: 200 или 404 `ORDER_NOT_FOUND` для чужого и несуществующего. */
    @GetMapping("/api/orders/{id}")
    fun get(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @PathVariable id: String,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = orderService.findForCustomer(id, customerId)) {
            is Outcome.Ok -> ResponseEntity.ok(outcome.value.toJson())
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
    }
}
