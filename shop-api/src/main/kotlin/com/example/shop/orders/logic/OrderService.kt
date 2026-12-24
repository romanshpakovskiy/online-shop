package com.example.shop.orders.logic

import com.example.shop.orders.infrastructure.OrderRepository
import com.example.shop.orders.infrastructure.toView
import com.example.shop.shared.CustomerNotFound
import com.example.shop.shared.OrderNotFound
import com.example.shop.shared.Outcome
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Заказы покупателя: список и чтение одного заказа в пределах демо-авторизации. */
@Service
internal class OrderService(private val repository: OrderRepository) {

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
}
