package com.example.shop.orders.infrastructure

import com.example.shop.orders.logic.OrderItem
import com.example.shop.orders.logic.OrderStatus
import com.example.shop.orders.logic.OrderView
import com.example.shop.shared.JdbcTime
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper

/** Позиция состава заказа — модель хранения (элемент JSONB `items`). */
data class OrderItemRow(val title: String, val amountMinor: Long)

/** Строка таблицы `orders` — модель хранения; в API попадает через явное преобразование. */
data class OrderRow(
    val id: Long,
    val customerId: String,
    val status: OrderStatus,
    val totalMinor: Long,
    val items: List<OrderItemRow>,
    val createdAt: Instant,
    val paidAt: Instant?,
)

/** Доступ к таблице `orders`: только явный параметризованный SQL через `JdbcClient`. */
@Repository
internal class OrderRepository(private val jdbc: JdbcClient) {

    private val json = JsonMapper.builder().build()

    /** Есть ли покупатель: список его заказов без покупателя — 404, а не пустой список. */
    fun customerExists(customerId: String): Boolean = jdbc
        .sql("SELECT EXISTS (SELECT 1 FROM customers WHERE id = :customer_id)")
        .param("customer_id", customerId)
        .query(Boolean::class.java)
        .single()

    /** Заказы покупателя, новые сверху. */
    fun listByCustomer(customerId: String): List<OrderRow> = jdbc
        .sql(
            """
            SELECT $COLUMNS
              FROM orders
             WHERE customer_id = :customer_id
             ORDER BY created_at DESC, id DESC
            """.trimIndent(),
        )
        .param("customer_id", customerId)
        .query { rs, _ -> mapRow(rs) }
        .list()

    /** Заказ по идентификатору в пределах покупателя (демо-авторизация). */
    fun findByIdAndCustomer(id: Long, customerId: String): OrderRow? = jdbc
        .sql(
            """
            SELECT $COLUMNS
              FROM orders
             WHERE id = :id AND customer_id = :customer_id
            """.trimIndent(),
        )
        .param("id", id)
        .param("customer_id", customerId)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    /** Создаёт новый неоплаченный заказ из товаров каталога (оформление с витрины). */
    fun insertNewOrder(
        customerId: String,
        totalMinor: Long,
        items: List<OrderItem>,
        createdAt: Instant,
    ): OrderRow {
        val itemsJson = json.writeValueAsString(
            items.map { item -> mapOf("title" to item.title, "amount_minor" to item.amountMinor) },
        )
        return jdbc
            .sql(
                """
                INSERT INTO orders (customer_id, status, total_minor, items, created_at)
                VALUES (:customer_id, 'NEW', :total_minor, CAST(:items AS JSONB), :created_at)
                RETURNING $COLUMNS
                """.trimIndent(),
            )
            .param("customer_id", customerId)
            .param("total_minor", totalMinor)
            .param("items", itemsJson)
            .param("created_at", JdbcTime.toDb(createdAt))
            .query { rs, _ -> mapRow(rs) }
            .single()
    }

    /**
     * Переход NEW → PAID условным UPDATE: заказ оплачивается ровно один раз.
     * Ноль строк — заказ уже оплачен (или не найден у покупателя).
     */
    fun markPaidIfNew(id: Long, customerId: String, paidAt: Instant): OrderRow? = jdbc
        .sql(
            """
            UPDATE orders
               SET status = 'PAID', paid_at = :paid_at
             WHERE id = :id AND customer_id = :customer_id AND status = 'NEW'
            RETURNING $COLUMNS
            """.trimIndent(),
        )
        .param("paid_at", JdbcTime.toDb(paidAt))
        .param("id", id)
        .param("customer_id", customerId)
        .query { rs, _ -> mapRow(rs) }
        .optional()
        .orElse(null)

    private fun mapRow(rs: ResultSet): OrderRow = OrderRow(
        id = rs.getLong("id"),
        customerId = rs.getString("customer_id"),
        status = OrderStatus.valueOf(rs.getString("status")),
        totalMinor = rs.getLong("total_minor"),
        items = parseItems(rs.getString("items")),
        createdAt = JdbcTime.fromDbRequired(rs, "created_at"),
        paidAt = JdbcTime.fromDb(rs, "paid_at"),
    )

    private fun parseItems(raw: String): List<OrderItemRow> =
        json.readTree(raw).values().map { node ->
            OrderItemRow(
                title = node.get("title").asString(),
                amountMinor = node.get("amount_minor").asLong(),
            )
        }

    private companion object {
        const val COLUMNS = "id, customer_id, status, total_minor, items, created_at, paid_at"
    }
}

/** Явное преобразование модели хранения в модель логики. */
internal fun OrderRow.toView(): OrderView = OrderView(
    id = id,
    customerId = customerId,
    status = status,
    items = items.map { OrderItem(title = it.title, amountMinor = it.amountMinor) },
    totalMinor = totalMinor,
    createdAt = createdAt,
    paidAt = paidAt,
)
