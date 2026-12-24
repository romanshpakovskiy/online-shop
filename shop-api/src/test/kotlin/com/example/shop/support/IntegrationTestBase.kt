package com.example.shop.support

import org.assertj.core.api.Assertions.assertThat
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
 * Оператор — локальный HTTP-stub [OperatorStubServer.shared]; воркер вебхуков
 * работает с укороченными интервалами, чтобы тесты не ждали секунды.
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
        /** Адрес контейнера и stub-оператора подставляются в настройки Spring до старта контекста. */
        @JvmStatic
        @DynamicPropertySource
        fun datasourceProperties(registry: DynamicPropertyRegistry) {
            val postgres = ShopPostgres.container
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("operator.base-url") { OperatorStubServer.shared.baseUrl }
            registry.add("operator.webhook.secret") { OperatorStubServer.TEST_WEBHOOK_SECRET }
            registry.add("operator.connect-timeout") { "500ms" }
            registry.add("operator.read-timeout") { "1s" }
            registry.add("webhook.worker.poll-interval") { "25ms" }
            registry.add("webhook.worker.retry-delays") { "50ms,50ms,50ms,50ms,50ms" }
            // Плановый цикл сверки в тестах запускается явно; расписание не должно
            // вмешиваться в сценарии T-05 и T-07. Маленькая страница списка операций
            // заставляет тесты сверки проходить курсор.
            registry.add("reconciliation.interval") { "1h" }
            registry.add("reconciliation.operator-page-size") { "2" }
        }
    }

    /** Чистая база и чистый stub-оператор перед каждым тестом: идентификаторы с нуля. */
    @BeforeEach
    fun resetDatabase() {
        jdbc.sql(
            """
            TRUNCATE ledger_entries, payments, orders, topups, webhook_events,
                     reconciliation_runs, products, accounts, customers
                RESTART IDENTITY CASCADE
            """.trimIndent(),
        ).update()
        jdbc.sql(
            "UPDATE reconciliation_state SET watermark_updated_at = '1970-01-01 00:00:00+00', watermark_seq = 0",
        ).update()
        OperatorStubServer.shared.reset()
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

    /**
     * Инвариант баланса (NFR-03): у каждого покупателя остаток счёта равен сумме
     * проводок леджера. Проверяется в конце каждого сценария.
     */
    protected fun assertBalanceInvariant() {
        val mismatches = jdbc.sql(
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
        assertThat(mismatches).describedAs("инвариант баланса: остаток счёта равен сумме леджера").isEmpty()
    }
}
