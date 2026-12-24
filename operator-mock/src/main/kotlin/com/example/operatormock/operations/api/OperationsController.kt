package com.example.operatormock.operations.api

import com.example.operatormock.operations.OperationQueryService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** API сведений об операциях оператора (AC-05): список за период и поиск одной операции. */
@RestController
class OperationsController(private val service: OperationQueryService) {

    @GetMapping("/operator/operations")
    fun list(
        @RequestParam("updated_since") updatedSince: String?,
        @RequestParam("limit") limit: Int?,
        @RequestParam("cursor") cursor: String?,
    ): OperationsPage = service.list(updatedSince, limit, cursor)

    @GetMapping("/operator/operations/{operationId}")
    fun byId(@PathVariable operationId: String): OperationResource = service.byId(operationId)

    @GetMapping("/operator/operations/by-reference/{reference}")
    fun byReference(@PathVariable reference: String): OperationResource = service.byReference(reference)
}
