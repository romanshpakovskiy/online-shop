package com.example.shop.it

import com.example.operatormock.OperatorMockApplication
import com.example.shop.ShopApiApplication
import com.example.shop.it.support.BalanceInvariant
import com.example.shop.it.support.ItMigrations
import com.example.shop.it.support.ItPostgres
import com.example.shop.it.support.OperatorMockClient
import com.example.shop.it.support.ShopApiClient
import java.net.ServerSocket
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource

/**
 * База интеграционных сценариев T-10 (ADR-0006): PostgreSQL 18 в Testcontainers
 * с двумя базами (`shop` и `operator`), оба приложения поднимаются в JVM теста
 * на случайных портах и общаются друг с другом по настоящему HTTP.
 *
 * Мок стартует первым: его адрес доставки вебхуков указывает на заранее выбранный
 * свободный порт магазина. Магазин стартует на этом порту и получает настоящий адрес
 * мока. Перезапуск магазина — закрытие контекста и новый запуск на том же порту
 * и той же базе: состояние процесса теряется, состояние базы и очередь мока остаются.
 *
 * По умолчанию плановый цикл сверки отключён (интервал 1 час), чтобы он не вмешивался
 * в сценарии вебхуков и оплат. Сценарии сверки перезапускают магазин с быстрым
 * интервалом через [restartShop] и [fastReconciliationConfig].
 */
internal abstract class IntegrationTestBase {

    protected lateinit var shop: ShopApiClient
    protected lateinit var operator: OperatorMockClient
    protected lateinit var shopJdbc: JdbcClient
    protected lateinit var operatorJdbc: JdbcClient

    private var shopContext: ConfigurableApplicationContext? = null
    private var operatorContext: ConfigurableApplicationContext? = null
    private var shopPort: Int = 0
    private var operatorPort: Int = 0

    @BeforeEach
    fun startApplications() {
        shopPort = freePort()
        shopJdbc = jdbcFor(ItPostgres.shopJdbcUrl)
        operatorJdbc = jdbcFor(ItPostgres.operatorJdbcUrl)

        val startedOperator = SpringApplicationBuilder(OperatorMockApplication::class.java)
            .run(*args(baseOperatorConfig()))
        operatorContext = startedOperator
        operatorPort = webPort(startedOperator)
        operator = OperatorMockClient("http://127.0.0.1:$operatorPort")

        shop = ShopApiClient("http://127.0.0.1:$shopPort")
        shopContext = startShop(initialShopConfig())
        cleanDatabases()
    }

    @AfterEach
    fun stopApplications() {
        closeShop()
        operatorContext?.close()
        operatorContext = null
    }

    /** Дополнительные настройки первого запуска магазина в конкретном тесте. */
    protected open fun initialShopConfig(): Map<String, String> = emptyMap()

    /** Конфигурация магазина с частым плановым циклом сверки для сценариев восстановления. */
    protected fun fastReconciliationConfig(): Map<String, String> =
        mapOf("reconciliation.interval" to FAST_RECONCILIATION_INTERVAL)

    /** Закрывает текущий контекст магазина и запускает новый на том же порту и базе. */
    protected fun restartShop(extra: Map<String, String> = emptyMap()) {
        resumeShop(extra)
    }

    /** Остановить магазин без запуска нового контекста — для сценария недоступности. */
    protected fun stopShop() {
        closeShop()
    }

    /** Запустить магазин после остановки/перезапуска на том же порту и той же базе. */
    protected fun resumeShop(extra: Map<String, String> = emptyMap()) {
        closeShop()
        shopContext = startShop(extra)
    }

    /** Сценарий заканчивается проверкой инварианта баланса (NFR-03). */
    protected fun assertBalanceInvariant() {
        BalanceInvariant.assertHolds(shopJdbc)
    }

    protected fun insertCustomer(id: String, name: String, initials: String, balanceMinor: Long = 0) {
        shopJdbc.sql("INSERT INTO customers (id, name, initials) VALUES (:id, :name, :initials)")
            .param("id", id)
            .param("name", name)
            .param("initials", initials)
            .update()
        shopJdbc.sql("INSERT INTO accounts (customer_id, balance_minor) VALUES (:customer_id, :balance_minor)")
            .param("customer_id", id)
            .param("balance_minor", balanceMinor)
            .update()
    }

    /**
     * Покупатель с доступным балансом, согласованным с леджером: зачисленное пополнение
     * и проводка TOPUP дают одинаковый остаток счёта и сумму леджера. Нужен сценариям
     * оплаты заказов, где проверяется списание, а не пополнение.
     */
    protected fun fundCustomer(customerId: String, amountMinor: Long) {
        insertCustomer(customerId, name = customerId, initials = "Т", balanceMinor = amountMinor)
        val topupId = shopJdbc.sql(
            """
            INSERT INTO topups (customer_id, idempotency_key, amount_minor, method, status, source,
                                created_at, paid_at, credited_at)
            VALUES (:customer_id, :idempotency_key, :amount_minor, 'CARD', 'CREDITED', 'WEBHOOK',
                    now(), now(), now())
            RETURNING id
            """.trimIndent(),
        )
            .param("customer_id", customerId)
            .param("idempotency_key", "fund-$customerId")
            .param("amount_minor", amountMinor)
            .query(Long::class.java)
            .single()
        shopJdbc.sql(
            """
            INSERT INTO ledger_entries (customer_id, entry_type, topup_id, amount_minor,
                                        balance_after_minor, created_at)
            VALUES (:customer_id, 'TOPUP', :topup_id, :amount_minor, :balance_after_minor, now())
            """.trimIndent(),
        )
            .param("customer_id", customerId)
            .param("topup_id", topupId)
            .param("amount_minor", amountMinor)
            .param("balance_after_minor", amountMinor)
            .update()
    }

    /** Заказ покупателя с одной позицией на всю сумму — заказы создаются тестовыми данными. */
    protected fun insertOrder(
        customerId: String,
        totalMinor: Long,
        createdAt: Instant = Instant.now(),
    ): Long = shopJdbc.sql(
        """
        INSERT INTO orders (customer_id, status, total_minor, items, created_at)
        VALUES (:customer_id, 'NEW', :total_minor, CAST(:items AS JSONB), :created_at)
        RETURNING id
        """.trimIndent(),
    )
        .param("customer_id", customerId)
        .param("total_minor", totalMinor)
        .param("items", """[{"title":"Товар","amount_minor":$totalMinor}]""")
        .param("created_at", dbTime(createdAt))
        .query(Long::class.java)
        .single()

    /** Запись RUNNING в журнале сверки — как будто цикл прервался перезапуском процесса. */
    protected fun insertRunningReconciliationRun(startedAt: Instant = Instant.now()): Long = shopJdbc.sql(
        """
        INSERT INTO reconciliation_runs (trigger_type, status, started_at)
        VALUES ('SCHEDULED', 'RUNNING', :started_at)
        RETURNING id
        """.trimIndent(),
    )
        .param("started_at", dbTime(startedAt))
        .query(Long::class.java)
        .single()

    protected fun balanceOf(customerId: String): Long = shopJdbc.sql(
        "SELECT balance_minor FROM accounts WHERE customer_id = :customer_id",
    )
        .param("customer_id", customerId)
        .query(Long::class.java)
        .single()

    protected fun shopCount(table: String): Long =
        shopJdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    protected fun operatorCount(table: String): Long =
        operatorJdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    protected fun topupDb(topupId: String): TopupDbState? = shopJdbc.sql(
        """
        SELECT status, source, failure_reason, reconciliation_run_id,
               created_at, paid_at, credited_at, failed_at
          FROM topups
         WHERE id = :id
        """.trimIndent(),
    )
        .param("id", topupId.toLong())
        .query { rs, _ -> mapTopup(rs) }
        .optional()
        .orElse(null)

    protected fun runDb(runId: Long): ReconciliationRunDbState? = shopJdbc.sql(
        """
        SELECT trigger_type, status, started_at, finished_at,
               scanned, credited, failed, expired, unknown, error
          FROM reconciliation_runs
         WHERE id = :id
        """.trimIndent(),
    )
        .param("id", runId)
        .query { rs, _ -> mapRun(rs) }
        .optional()
        .orElse(null)

    protected fun dbTime(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)

    private fun mapTopup(rs: ResultSet): TopupDbState = TopupDbState(
        status = rs.getString("status"),
        source = rs.getString("source"),
        failureReason = rs.getString("failure_reason"),
        reconciliationRunId = rs.getObject("reconciliation_run_id")?.let { (it as Number).toLong() },
        createdAt = instant(rs, "created_at"),
        paidAt = instant(rs, "paid_at"),
        creditedAt = instant(rs, "credited_at"),
        failedAt = instant(rs, "failed_at"),
    )

    private fun mapRun(rs: ResultSet): ReconciliationRunDbState = ReconciliationRunDbState(
        trigger = rs.getString("trigger_type"),
        status = rs.getString("status"),
        startedAt = instant(rs, "started_at"),
        finishedAt = instant(rs, "finished_at"),
        scanned = rs.getInt("scanned"),
        credited = rs.getInt("credited"),
        failed = rs.getInt("failed"),
        expired = rs.getInt("expired"),
        unknown = rs.getInt("unknown"),
        error = rs.getString("error"),
    )

    private fun instant(rs: ResultSet, column: String): Instant? =
        rs.getObject(column, OffsetDateTime::class.java)?.toInstant()

    private fun cleanDatabases() {
        shopJdbc.sql(
            """
            TRUNCATE TABLE ledger_entries, payments, orders, topups, webhook_events,
                           reconciliation_runs, products, accounts, customers
                RESTART IDENTITY CASCADE
            """.trimIndent(),
        ).update()
        shopJdbc.sql(
            "UPDATE reconciliation_state SET watermark_updated_at = '1970-01-01 00:00:00+00', watermark_seq = 0",
        ).update()
        operatorJdbc.sql("TRUNCATE TABLE deliveries, payments RESTART IDENTITY CASCADE").update()
    }

    private fun startShop(extra: Map<String, String>): ConfigurableApplicationContext =
        SpringApplicationBuilder(ShopApiApplication::class.java).run(*args(baseShopConfig() + extra))

    private fun closeShop() {
        shopContext?.close()
        shopContext = null
    }

    private fun baseShopConfig(): Map<String, String> = mapOf(
        "server.port" to shopPort.toString(),
        "spring.application.name" to "shop-api",
        "spring.datasource.url" to ItPostgres.shopJdbcUrl,
        "spring.datasource.username" to ItPostgres.username,
        "spring.datasource.password" to ItPostgres.password,
        "spring.flyway.locations" to ItMigrations.location("shop", "V1__shop_schema.sql"),
        "spring.jackson.property-naming-strategy" to "SNAKE_CASE",
        "operator.base-url" to "http://127.0.0.1:$operatorPort",
        "operator.connect-timeout" to "1s",
        "operator.read-timeout" to "3s",
        "operator.webhook.secret" to TEST_WEBHOOK_SECRET,
        "webhook.worker.poll-interval" to "25ms",
        "webhook.worker.threads" to "4",
        "webhook.worker.batch-size" to "50",
        "webhook.worker.max-attempts" to "5",
        "webhook.worker.retry-delays" to "50ms,50ms,50ms,50ms",
        "reconciliation.interval" to "1h",
        "reconciliation.overlap" to "5m",
        "reconciliation.stale-run-timeout" to "100ms",
        "reconciliation.stuck-topup-threshold" to "10m",
        "reconciliation.refresh-limit" to "2s",
    )

    private fun baseOperatorConfig(): Map<String, String> = mapOf(
        "server.port" to "0",
        "spring.application.name" to "operator-mock",
        "spring.datasource.url" to ItPostgres.operatorJdbcUrl,
        "spring.datasource.username" to ItPostgres.username,
        "spring.datasource.password" to ItPostgres.password,
        "spring.flyway.locations" to ItMigrations.location("operator", "V1__operator_schema.sql"),
        "operator.webhook.url" to "http://127.0.0.1:$shopPort/api/operator/webhooks",
        "operator.webhook.secret" to TEST_WEBHOOK_SECRET,
        "operator.payments.confirm-delay" to "30ms",
        "operator.scanner.interval" to "25ms",
        "operator.dispatcher.poll-interval" to "25ms",
        "operator.dispatcher.backoff-initial" to "200ms",
        "operator.dispatcher.backoff-max" to "1s",
        "operator.dispatcher.claim-lease" to "2s",
    )

    private fun args(config: Map<String, String>): Array<String> =
        config.map { (key, value) -> "--$key=$value" }.toTypedArray()

    private fun webPort(context: ConfigurableApplicationContext): Int =
        requireNotNull((context as WebServerApplicationContext).webServer).port

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun jdbcFor(url: String): JdbcClient = JdbcClient.create(
        DriverManagerDataSource(url, ItPostgres.username, ItPostgres.password),
    )

    /** Состояние пополнения в базе магазина — для проверок после асинхронных шагов. */
    protected data class TopupDbState(
        val status: String,
        val source: String?,
        val failureReason: String?,
        val reconciliationRunId: Long?,
        val createdAt: Instant?,
        val paidAt: Instant?,
        val creditedAt: Instant?,
        val failedAt: Instant?,
    )

    /** Запись журнала сверки в базе магазина. */
    protected data class ReconciliationRunDbState(
        val trigger: String,
        val status: String,
        val startedAt: Instant?,
        val finishedAt: Instant?,
        val scanned: Int,
        val credited: Int,
        val failed: Int,
        val expired: Int,
        val unknown: Int,
        val error: String?,
    )

    companion object {
        /** Общий секрет подписи вебхуков обоих приложений в тестах. */
        const val TEST_WEBHOOK_SECRET = "it-webhook-secret-t10"

        /** Частый плановый цикл сверки для сценариев восстановления. */
        const val FAST_RECONCILIATION_INTERVAL = "75ms"
    }
}
