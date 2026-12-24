package com.example.shop.support

import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc

/**
 * База интеграционных тестов shop-api: Spring-контекст на настоящей PostgreSQL из
 * [ShopPostgres.container], миграции Flyway применяются при старте контекста.
 * HTTP-слой — MockMvc: контроллеры и обработчик ошибок без сокета.
 */
@SpringBootTest
@AutoConfigureMockMvc
abstract class IntegrationTestBase {

    /** HTTP-слой без сокета: контроллеры, обработчик ошибок, форма JSON. */
    @Autowired
    protected lateinit var mockMvc: MockMvc

    /** Прямой доступ к базе: подготовка данных и проверка схемы — данные тест готовит сам. */
    @Autowired
    protected lateinit var jdbc: JdbcClient

    companion object {
        /** Адрес контейнера подставляется в настройки Spring до старта контекста. */
        @JvmStatic
        @DynamicPropertySource
        fun datasourceProperties(registry: DynamicPropertyRegistry) {
            val postgres = ShopPostgres.container
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    /** Чистая база перед каждым тестом: операции стёрты, идентификаторы с нуля. */
    @BeforeEach
    fun resetDatabase() {
        jdbc.sql(
            """
            TRUNCATE ledger_entries, payments, orders, topups, webhook_events,
                     reconciliation_runs, accounts, customers
                RESTART IDENTITY CASCADE
            """.trimIndent(),
        ).update()
        jdbc.sql(
            "UPDATE reconciliation_state SET watermark_updated_at = '1970-01-01 00:00:00+00', watermark_seq = 0",
        ).update()
    }

    /** Покупатель со счётом; демо-данные в эти тесты не участвуют (их сеет миграция профиля demo). */
    protected fun insertCustomer(id: String, name: String, initials: String, balanceMinor: Long = 0) {
        jdbc.sql("INSERT INTO customers (id, name, initials) VALUES (:id, :name, :initials)")
            .param("id", id)
            .param("name", name)
            .param("initials", initials)
            .update()
        jdbc.sql("INSERT INTO accounts (customer_id, balance_minor) VALUES (:customer_id, :balance_minor)")
            .param("customer_id", id)
            .param("balance_minor", balanceMinor)
            .update()
    }

    /** Пополнение в заданном статусе; время зачисления или отказа ставится по статусу. */
    protected fun insertTopup(
        customerId: String,
        idempotencyKey: String,
        amountMinor: Long,
        status: String,
        method: String = "CARD",
    ): Long = jdbc.sql(
        """
        INSERT INTO topups (customer_id, idempotency_key, amount_minor, method, status, created_at,
                            credited_at, failed_at)
        VALUES (:customer_id, :idempotency_key, :amount_minor, :method, :status, now(),
                CASE WHEN :status = 'CREDITED' THEN now() END,
                CASE WHEN :status = 'FAILED' THEN now() END)
        RETURNING id
        """.trimIndent(),
    )
        .param("customer_id", customerId)
        .param("idempotency_key", idempotencyKey)
        .param("amount_minor", amountMinor)
        .param("method", method)
        .param("status", status)
        .query { rs, _ -> rs.getLong("id") }
        .single()
}
