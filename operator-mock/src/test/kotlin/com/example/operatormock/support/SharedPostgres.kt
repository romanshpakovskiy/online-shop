package com.example.operatormock.support

import java.sql.DriverManager
import org.testcontainers.postgresql.PostgreSQLContainer

/** Один контейнер PostgreSQL 18 на все тесты модуля (задача T-03). */
object SharedPostgres {

    private val container: PostgreSQLContainer = PostgreSQLContainer("postgres:18-alpine").apply {
        start()
    }

    val jdbcUrl: String get() = container.jdbcUrl
    val username: String get() = container.username
    val password: String get() = container.password

    /** Чистые таблицы и последовательности перед каждым сценарием; до первой миграции таблиц нет. */
    fun reset() {
        DriverManager.getConnection(jdbcUrl, username, password).use { connection ->
            val existing = mutableSetOf<String>()
            connection.metaData.getTables(null, null, "%", arrayOf("TABLE")).use { tables ->
                while (tables.next()) {
                    existing.add(tables.getString("TABLE_NAME").lowercase())
                }
            }
            val toTruncate = listOf("deliveries", "payments").filter { it in existing }
            if (toTruncate.isNotEmpty()) {
                connection.createStatement().use { statement ->
                    statement.execute("TRUNCATE TABLE ${toTruncate.joinToString(", ")} RESTART IDENTITY CASCADE")
                }
            }
        }
    }
}
