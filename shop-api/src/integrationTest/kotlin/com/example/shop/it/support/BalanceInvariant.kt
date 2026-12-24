package com.example.shop.it.support

import org.assertj.core.api.Assertions.assertThat
import org.springframework.jdbc.core.simple.JdbcClient

/**
 * Инвариант баланса (NFR-03, ADR-0002): для каждого покупателя доступный остаток
 * счёта равен сумме проводок его леджера. Проверяется в конце каждого сценария,
 * включая сценарии со сбоями и перезапуском.
 */
internal object BalanceInvariant {

    fun assertHolds(shopJdbc: JdbcClient) {
        val mismatches = shopJdbc.sql(
            """
            SELECT COALESCE(a.customer_id, l.customer_id) AS customer_id,
                   COALESCE(a.balance_minor, 0) AS balance_minor,
                   COALESCE(l.ledger_total, 0) AS ledger_total
              FROM accounts a
              FULL OUTER JOIN (
                  SELECT customer_id, SUM(amount_minor) AS ledger_total
                    FROM ledger_entries
                   GROUP BY customer_id
              ) l ON l.customer_id = a.customer_id
             WHERE COALESCE(a.balance_minor, 0) <> COALESCE(l.ledger_total, 0)
            """.trimIndent(),
        )
            .query { rs, _ ->
                "${rs.getString("customer_id")}: баланс ${rs.getLong("balance_minor")} " +
                    "против леджера ${rs.getLong("ledger_total")}"
            }
            .list()
        assertThat(mismatches)
            .describedAs("инвариант баланса: остаток счёта равен сумме леджера")
            .isEmpty()
    }
}
