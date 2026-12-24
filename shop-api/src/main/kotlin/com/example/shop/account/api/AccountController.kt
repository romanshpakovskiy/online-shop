package com.example.shop.account.api

import com.example.shop.account.logic.AccountService
import com.example.shop.shared.CustomerHeaderRequired
import com.example.shop.shared.Outcome
import com.example.shop.shared.toResponseEntity
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

/** Заголовок демо-авторизации: выбор покупателя, не защита (docs/architecture.md, §10). */
internal const val CUSTOMER_ID_HEADER = "X-Customer-Id"

@RestController
internal class AccountController(private val accountService: AccountService) {

    /**
     * `GET /api/account` — баланс и сумма в обработке выбранного покупателя.
     * Нет заголовка — `400 CUSTOMER_HEADER_REQUIRED`, неизвестный покупатель — `404 CUSTOMER_NOT_FOUND`.
     */
    @GetMapping("/api/account")
    fun account(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerId: String?,
    ): ResponseEntity<*> {
        val id = customerId?.trim()
        if (id.isNullOrEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = accountService.findAccount(id)) {
            is Outcome.Ok -> ResponseEntity.ok(outcome.value.toJson())
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
    }
}
