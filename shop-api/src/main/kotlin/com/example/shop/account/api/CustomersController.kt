package com.example.shop.account.api

import com.example.shop.account.logic.AccountService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
internal class CustomersController(private val accountService: AccountService) {

    /** `GET /api/customers` — демо-покупатели для переключателя в шапке. */
    @GetMapping("/api/customers")
    fun customers(): ResponseEntity<List<CustomerJson>> {
        val customers = accountService.listCustomers().map { it.toJson() }
        return ResponseEntity.ok(customers)
    }
}
