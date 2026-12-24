package com.example.shop.it.support

import java.sql.DriverManager
import org.testcontainers.postgresql.PostgreSQLContainer

/**
 * Один контейнер PostgreSQL 18 на весь прогон интеграционных тестов (ADR-0006).
 * Внутри — две независимые базы, как в `deploy/postgres-init.sql`: `shop` для магазина
 * и `operator` для мока оператора. Обе создаются один раз при первом обращении.
 */
internal object ItPostgres {

    private const val USERNAME = "app"
    private const val PASSWORD = "app"

    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("postgres")
            .withUsername(USERNAME)
            .withPassword(PASSWORD)
            .also { postgres ->
                postgres.start()
                createDatabase(postgres, "shop")
                createDatabase(postgres, "operator")
            }
    }

    private val baseUrl: String
        get() = container.jdbcUrl.substringBeforeLast('/')

    /** URL базы магазина; контейнер поднимается при первом обращении. */
    val shopJdbcUrl: String get() = "${baseUrl}/shop"

    /** URL базы оператора; контейнер поднимается при первом обращении. */
    val operatorJdbcUrl: String get() = "${baseUrl}/operator"

    val username: String get() = USERNAME
    val password: String get() = PASSWORD

    private fun createDatabase(postgres: PostgreSQLContainer, name: String) {
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE DATABASE $name")
            }
        }
    }
}
