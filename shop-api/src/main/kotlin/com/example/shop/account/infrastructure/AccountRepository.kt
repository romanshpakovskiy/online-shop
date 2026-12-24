package com.example.shop.account.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Строка таблицы `customers` — модель хранения, в API попадает через явное преобразование. */
data class CustomerRow(val id: String, val name: String, val initials: String)

/** Баланс покупателя и сумма пополнений в обработке — модель хранения, не API. */
data class AccountRow(
    val customer: CustomerRow,
    val availableMinor: Long,
    val pendingMinor: Long,
)

/** Доступ к данным только через `JdbcClient` с явным параметризованным SQL, без JPA. */
@Repository
internal class AccountRepository(private val jdbc: JdbcClient) {

    /** Демо-покупатели для переключателя в шапке. */
    fun listCustomers(): List<CustomerRow> =
        jdbc.sql("SELECT id, name, initials FROM customers ORDER BY id")
            .query { rs, _ ->
                CustomerRow(
                    id = rs.getString("id"),
                    name = rs.getString("name"),
                    initials = rs.getString("initials"),
                )
            }
            .list()

    /**
     * Покупатель, его баланс и сумма пополнений в обработке — одним запросом.
     * `pending_minor` — сумма пополнений в статусе `PROCESSING` (docs/architecture.md, §10).
     * Счёта может не быть — покупатель без зачислений читается как нулевой баланс.
     */
    fun findAccount(customerId: String): AccountRow? =
        jdbc.sql(
            """
            SELECT c.id AS customer_id, c.name, c.initials,
                   COALESCE(a.balance_minor, 0) AS available_minor,
                   COALESCE((
                       SELECT SUM(t.amount_minor)
                         FROM topups t
                        WHERE t.customer_id = c.id AND t.status = 'PROCESSING'
                   ), 0) AS pending_minor
              FROM customers c
              LEFT JOIN accounts a ON a.customer_id = c.id
             WHERE c.id = :customer_id
            """.trimIndent(),
        )
            .param("customer_id", customerId)
            .query { rs, _ ->
                AccountRow(
                    customer = CustomerRow(
                        id = rs.getString("customer_id"),
                        name = rs.getString("name"),
                        initials = rs.getString("initials"),
                    ),
                    availableMinor = rs.getLong("available_minor"),
                    pendingMinor = rs.getLong("pending_minor"),
                )
            }
            .optional()
            .orElse(null)
}
