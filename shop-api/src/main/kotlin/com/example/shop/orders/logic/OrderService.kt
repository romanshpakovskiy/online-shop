package com.example.shop.orders.logic

import com.example.shop.catalog.logic.CatalogService
import com.example.shop.orders.infrastructure.OrderRepository
import com.example.shop.orders.infrastructure.toView
import com.example.shop.shared.CustomerNotFound
import com.example.shop.shared.InvalidRequest
import com.example.shop.shared.OrderNotFound
import com.example.shop.shared.Outcome
import com.example.shop.shared.ProductNotFound
import java.time.Instant
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Заказы покупателя: список, чтение и оформление заказа из каталога в пределах демо-авторизации. */
@Service
internal class OrderService(
    private val repository: OrderRepository,
    private val catalog: CatalogService,
) {

    /** Заказы покупателя; неизвестный покупатель — `CUSTOMER_NOT_FOUND`. */
    @Transactional(readOnly = true)
    fun listForCustomer(customerId: String): Outcome<List<OrderView>> {
        if (!repository.customerExists(customerId)) {
            return Outcome.Err(CustomerNotFound(customerId))
        }
        return Outcome.Ok(repository.listByCustomer(customerId).map { it.toView() })
    }

    /** Заказ покупателя; чужой и несуществующий неотличимы — `ORDER_NOT_FOUND`. */
    @Transactional(readOnly = true)
    fun findForCustomer(rawId: String, customerId: String): Outcome<OrderView> {
        val id = rawId.trim().toLongOrNull()
        val row = id?.let { repository.findByIdAndCustomer(it, customerId) }
        return row?.let { Outcome.Ok(it.toView()) } ?: Outcome.Err(OrderNotFound(rawId))
    }

    /** Оформляет новый неоплаченный заказ из одного товара каталога. */
    @Transactional
    @Suppress("ReturnCount") // ранние проверки покупателя и товара читаются лучше вложенных when
    fun createFromProduct(customerId: String, rawProductId: String?): Outcome<OrderView> {
        if (!repository.customerExists(customerId)) {
            return Outcome.Err(CustomerNotFound(customerId))
        }
        val productId = rawProductId?.trim()?.toLongOrNull()
            ?: return Outcome.Err(InvalidRequest(field = "product_id"))
        val product = catalog.product(productId)
            ?: return Outcome.Err(ProductNotFound(rawProductId.trim()))
        val items = listOf(OrderItem(title = product.title, amountMinor = product.priceMinor))
        val row = repository.insertNewOrder(
            customerId = customerId,
            totalMinor = product.priceMinor,
            items = items,
            createdAt = Instant.now(),
        )
        return Outcome.Ok(row.toView())
    }
}
