package com.example.operatormock.admin

import com.example.operatormock.operations.api.OperationResource
import com.example.operatormock.payments.api.toOperationResource
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/** Административные действия над платежом: отказ и повторная доставка (architecture.md, §9). */
@RestController
class AdminPaymentsController(private val service: AdminPaymentsService) {

    @PostMapping("/admin/payments/{reference}/fail")
    fun fail(@PathVariable reference: String): OperationResource = service.fail(reference).toOperationResource()

    @PostMapping("/admin/payments/{reference}/redeliver")
    fun redeliver(@PathVariable reference: String): RedeliveryResource = service.redeliver(reference)
}
