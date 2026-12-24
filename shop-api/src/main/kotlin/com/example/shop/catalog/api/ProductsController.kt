package com.example.shop.catalog.api

import com.example.shop.catalog.logic.CatalogService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** API витрины: реальные товары каталога для экрана «Каталог». */
@RestController
internal class ProductsController(private val catalogService: CatalogService) {

    /** `GET /api/products` — список товаров каталога. */
    @GetMapping("/api/products")
    fun products(): ResponseEntity<List<ProductJson>> =
        ResponseEntity.ok(catalogService.products().map { it.toJson() })
}
