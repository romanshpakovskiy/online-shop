package com.example.shop.support

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Контекст поднимается на настоящей PostgreSQL из Testcontainers и применяет миграцию V1. */
internal class DatabaseSchemaTest : IntegrationTestBase() {

    @Test
    fun `контекст поднимается на настоящей PostgreSQL и применяет миграцию V1`() {
        val applied = jdbc.sql("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success")
            .query(Long::class.java)
            .single()
        assertThat(applied).isEqualTo(1)
    }

    @Test
    fun `миграция V1 создаёт все таблицы базы shop`() {
        val tables = jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")
            .query(String::class.java)
            .list()
        assertThat(tables).contains(
            "customers",
            "accounts",
            "topups",
            "orders",
            "payments",
            "ledger_entries",
            "webhook_events",
            "reconciliation_state",
            "reconciliation_runs",
        )
    }

    @Test
    fun `водяной знак сверки существует в единственном экземпляре`() {
        val rows = jdbc.sql("SELECT COUNT(*) FROM reconciliation_state")
            .query(Long::class.java)
            .single()
        assertThat(rows).isEqualTo(1)
    }
}
