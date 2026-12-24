package com.example.shop.shared

import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Граница JDBC для timestamptz: pgjdbc не принимает и не возвращает Instant
 * напрямую, поэтому в параметрах и результатах используется OffsetDateTime в UTC,
 * а внутри приложения — Instant (AGENTS.md «Деньги и время»).
 */
object JdbcTime {

    fun toDb(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)

    fun fromDb(resultSet: ResultSet, column: String): Instant? =
        resultSet.getObject(column, OffsetDateTime::class.java)?.toInstant()

    fun fromDbRequired(resultSet: ResultSet, column: String): Instant =
        requireNotNull(fromDb(resultSet, column)) { "колонка $column не должна быть NULL" }
}
