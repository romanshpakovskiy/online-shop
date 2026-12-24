package com.example.operatormock.admin

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** Очередь доставок и FLUSH накопленных доставок (architecture.md, §9). */
@RestController
class AdminDeliveriesController(private val service: AdminDeliveriesService) {

    @GetMapping("/admin/deliveries")
    fun list(
        @RequestParam("status") status: String?,
        @RequestParam("limit") limit: Int?,
        @RequestParam("offset") offset: Int?,
    ): DeliveriesPage = service.list(status, limit, offset)

    @PostMapping("/admin/dispatch/flush")
    fun flush(): FlushResource = service.flush()
}
