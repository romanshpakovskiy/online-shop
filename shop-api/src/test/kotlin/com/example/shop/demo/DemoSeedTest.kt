package com.example.shop.demo

import com.example.shop.support.IntegrationTestBase
import com.example.shop.support.ShopPostgres
import java.time.Instant
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.ClassPathResource
import org.springframework.test.web.servlet.get
import tools.jackson.databind.json.JsonMapper

/** Демо-данные V900: согласованность с леджером и включение только профилем demo. */
internal class DemoSeedTest : IntegrationTestBase() {

    @Autowired
    private lateinit var dataSource: DataSource

    @Test
    @Suppress("LongMethod") // цельный сценарий демо-данных с проверками полей через API
    fun `демо-данные согласованы с леджером и инвариант баланса выполнен`() {
        executeSeedScript()

        val accounts = jdbc.sql("SELECT customer_id, balance_minor FROM accounts ORDER BY customer_id")
            .query { rs, _ -> rs.getString("customer_id") to rs.getLong("balance_minor") }
            .list()
        assertThat(accounts).containsExactly("alice" to 25_000L, "roman" to 10_000L)

        mockMvc.get("/api/account") { header("X-Customer-Id", "roman") }.andExpect {
            status { isOk() }
            jsonPath("available_minor") { value(10_000) }
            jsonPath("pending_minor") { value(0) }
        }
        mockMvc.get("/api/account") { header("X-Customer-Id", "alice") }.andExpect {
            status { isOk() }
            jsonPath("available_minor") { value(25_000) }
        }

        val orders = mockMvc.get("/api/orders") { header("X-Customer-Id", "roman") }.andReturn()
        assertThat(orders.response.status).isEqualTo(200)
        val unpaid = JSON.readTree(orders.response.contentAsString).values()
            .filter { it.get("status").asString() == "NEW" }
        assertThat(unpaid).hasSize(2)
        assertThat(unpaid.map { it.get("total_minor").asLong() }).containsOnly(8_000L)

        val restoredTopup = jdbc.sql(
            """
            SELECT t.id, t.reconciliation_run_id, t.credited_at, r.status
              FROM topups t
              JOIN reconciliation_runs r ON r.id = t.reconciliation_run_id
             WHERE t.customer_id = 'roman' AND t.source = 'RECONCILIATION'
            """.trimIndent(),
        )
            .query { rs, _ ->
                RestoredSeedRow(
                    id = rs.getLong("id"),
                    runId = rs.getLong("reconciliation_run_id"),
                    creditedAt = rs.getObject("credited_at", java.time.OffsetDateTime::class.java).toInstant(),
                    runStatus = rs.getString("status"),
                )
            }
            .single()
        assertThat(restoredTopup.runStatus).isEqualTo("DONE")
        assertThat(restoredTopup.creditedAt).isAfter(Instant.now().minusSeconds(30 * 86_400L))

        val history = mockMvc.get("/api/history") { header("X-Customer-Id", "roman") }.andReturn()
        assertThat(history.response.status).isEqualTo(200)
        val page = JSON.readTree(history.response.contentAsString)
        assertThat(page.get("available_minor").asLong()).isEqualTo(10_000)
        assertThat(page.get("pending_minor").asLong()).isEqualTo(0)
        assertThat(page.get("restored_30d").get("count").asLong()).isEqualTo(1)
        assertThat(page.get("restored_30d").get("amount_minor").asLong()).isEqualTo(10_000)
        val items = page.get("items")
        assertThat(items.size()).isEqualTo(1)
        val restoredItem = items.get(0)
        assertThat(restoredItem.get("restored").asBoolean()).isTrue()
        assertThat(restoredItem.get("topup_id").asString()).isEqualTo(restoredTopup.id.toString())
        assertThat(restoredItem.get("reconciliation_run_id").asString()).isEqualTo(restoredTopup.runId.toString())
        assertThat(restoredItem.get("restored_at").isNull).isFalse()
        assertThat(restoredItem.get("balance_after_minor").asLong()).isEqualTo(10_000)

        val aliceHistory = mockMvc.get("/api/history") { header("X-Customer-Id", "alice") }.andReturn()
        val alicePage = JSON.readTree(aliceHistory.response.contentAsString)
        assertThat(alicePage.get("available_minor").asLong()).isEqualTo(25_000)
        assertThat(alicePage.get("restored_30d").get("count").asLong()).isEqualTo(0)
        assertBalanceInvariant()
    }

    @Test
    @Suppress("LongMethod") // проверка профиля demo: чтение конфигурации и настоящий прогон Flyway в отдельной схеме
    fun `демо-данные не применяются без профиля demo, а профиль demo применяет V900 через Flyway`() {
        val applied = jdbc.sql("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '900'")
            .query(Long::class.java)
            .single()
        assertThat(applied).isEqualTo(0)

        val demoConfig = YamlPropertiesFactoryBean().also { bean ->
            bean.setResources(ClassPathResource("application-demo.yml"))
            bean.afterPropertiesSet()
        }.`object`
        val locations = requireNotNull(demoConfig) { "application-demo.yml не читается" }
            .getProperty("spring.flyway.locations")
        assertThat(locations).isEqualTo("classpath:db/migration,classpath:db/seed")

        val schema = "demo_profile_test"
        jdbc.sql("DROP SCHEMA IF EXISTS $schema CASCADE").update()
        jdbc.sql("CREATE SCHEMA $schema").update()
        try {
            val postgres = ShopPostgres.container
            val result = Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations(*locations.split(',').map { it.trim() }.toTypedArray())
                .schemas(schema)
                .defaultSchema(schema)
                .createSchemas(false)
                .load()
                .migrate()
            assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(2)
            assertThat(
                jdbc.sql("SELECT COUNT(*) FROM $schema.flyway_schema_history WHERE version = '900'")
                    .query(Long::class.java)
                    .single(),
            ).isEqualTo(1)
            assertThat(jdbc.sql("SELECT COUNT(*) FROM $schema.customers").query(Long::class.java).single())
                .isEqualTo(2)
            assertThat(jdbc.sql("SELECT COUNT(*) FROM $schema.orders").query(Long::class.java).single())
                .isEqualTo(2)
            assertThat(jdbc.sql("SELECT COUNT(*) FROM $schema.topups").query(Long::class.java).single())
                .isEqualTo(2)
            assertThat(jdbc.sql("SELECT COUNT(*) FROM $schema.ledger_entries").query(Long::class.java).single())
                .isEqualTo(2)
            assertThat(
                jdbc.sql(
                    """
                    SELECT COUNT(*) FROM $schema.accounts a
                     WHERE a.balance_minor <> (
                         SELECT COALESCE(SUM(l.amount_minor), 0)
                           FROM $schema.ledger_entries l
                          WHERE l.customer_id = a.customer_id
                     )
                    """.trimIndent(),
                ).query(Long::class.java).single(),
            ).isEqualTo(0)
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS $schema CASCADE").update()
        }
        assertBalanceInvariant()
    }

    private fun executeSeedScript() {
        val statements = resourceText("db/seed/V900__demo_data.sql")
            .lines()
            .filterNot { line -> line.trimStart().startsWith("--") }
            .joinToString(separator = "\n")
            .split(';')
            .map { statement -> statement.trim() }
            .filter { statement -> statement.isNotEmpty() }
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statements.forEach { sql -> statement.execute(sql) }
            }
        }
    }

    private fun resourceText(path: String): String {
        val stream = requireNotNull(javaClass.classLoader.getResourceAsStream(path)) {
            "ресурс $path не найден в classpath"
        }
        return stream.bufferedReader().use { reader -> reader.readText() }
    }

    private data class RestoredSeedRow(
        val id: Long,
        val runId: Long,
        val creditedAt: Instant,
        val runStatus: String,
    )

    private companion object {
        val JSON = JsonMapper.builder().build()
    }
}
