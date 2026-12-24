package com.example.operatormock.support

import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import tools.jackson.databind.json.JsonMapper

/** Прямой доступ к базе теста и проверки целостности после сценариев (T-03). */
object TestDb {

    private val json = JsonMapper.builder().build()

    fun <T> query(sql: String, params: List<String> = emptyList(), mapper: (ResultSet) -> T): List<T> {
        DriverManager.getConnection(SharedPostgres.jdbcUrl, SharedPostgres.username, SharedPostgres.password).use {
                connection ->
            connection.prepareStatement(sql).use { statement ->
                return readRows(statement, params, mapper)
            }
        }
    }

    fun execute(sql: String, params: List<String> = emptyList()) {
        DriverManager.getConnection(SharedPostgres.jdbcUrl, SharedPostgres.username, SharedPostgres.password).use {
                connection ->
            connection.prepareStatement(sql).use { statement ->
                bind(statement, params)
                statement.executeUpdate()
            }
        }
    }

    private fun <T> readRows(statement: PreparedStatement, params: List<String>, mapper: (ResultSet) -> T): List<T> {
        bind(statement, params)
        statement.executeQuery().use { resultSet ->
            val result = mutableListOf<T>()
            while (resultSet.next()) {
                result.add(mapper(resultSet))
            }
            return result
        }
    }

    private fun bind(statement: PreparedStatement, params: List<String>) {
        params.forEachIndexed { index, value -> statement.setString(index + 1, value) }
    }

    fun scalar(sql: String, params: List<String> = emptyList()): String? = query(sql, params) { it.getString(1) }
        .firstOrNull()

    fun paymentStatus(reference: String): String? = scalar(
        "SELECT status FROM payments WHERE merchant_reference = ?",
        listOf(reference),
    )

    fun deliveryStatus(reference: String): String? = scalar(
        "SELECT status FROM deliveries WHERE reference = ?",
        listOf(reference),
    )

    fun deliveryAttempts(reference: String): Int = scalar(
        "SELECT attempts::text FROM deliveries WHERE reference = ?",
        listOf(reference),
    )?.toInt() ?: 0

    fun paymentCount(): Int = scalar("SELECT COUNT(*)::text FROM payments")?.toInt() ?: 0

    /**
     * Инвариант сценария: у платежа не более одного события каждого типа,
     * каждая доставка ссылается на существующий платёж, payload согласован
     * с колонками строки доставки.
     */
    fun assertDeliveryInvariants() {
        val duplicated = query(
            """
            SELECT p.merchant_reference, d.event_type
              FROM deliveries d JOIN payments p ON p.id = d.operation_id
             GROUP BY p.merchant_reference, d.event_type
            HAVING COUNT(*) > 1
            """.trimIndent(),
        ) { "${it.getString(1)}:${it.getString(2)}" }
        assertTrue(duplicated.isEmpty(), "У платежа больше одного события одного типа: $duplicated")

        val orphanCount = scalar(
            """
            SELECT COUNT(*)::text FROM deliveries d
              LEFT JOIN payments p ON p.id = d.operation_id
             WHERE p.id IS NULL
            """.trimIndent(),
        )?.toInt() ?: 0
        assertEquals(0, orphanCount, "Доставки, ссылающиеся на несуществующие платежи")

        query(
            "SELECT event_id::text, operation_id::text, event_type, payload FROM deliveries",
        ) { resultSet ->
            val eventId = resultSet.getString(1)
            val operationId = resultSet.getString(2)
            val eventType = resultSet.getString(3)
            val payload = resultSet.getString(4)
            val node = json.readTree(payload)
            assertEquals(eventId, node.get("event_id").asString(), "payload.event_id согласован с колонкой")
            assertEquals(operationId, node.get("operation_id").asString(), "payload.operation_id согласован с колонкой")
            assertEquals(eventType, node.get("type").asString(), "payload.type согласован с колонкой")
        }
    }
}
