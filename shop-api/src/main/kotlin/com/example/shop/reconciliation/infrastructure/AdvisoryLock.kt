package com.example.shop.reconciliation.infrastructure

import javax.sql.DataSource
import org.springframework.stereotype.Component

/**
 * Сессионная advisory-блокировка PostgreSQL для взаимоисключения циклов сверки
 * (docs/architecture.md, §3.4 и §8). Блокировка живёт на выделенном соединении,
 * пока выполняется цикл, и освобождается при падении процесса вместе с соединением.
 * Соединение всегда возвращается в пул с явным `pg_advisory_unlock`.
 */
@Component
internal class AdvisoryLock(private val dataSource: DataSource) {

    /**
     * Пытается взять блокировку по ключу. Если она занята другим циклом, возвращает null,
     * не выполняя действие. Иначе выполняет [action] и освобождает блокировку в finally.
     */
    @Suppress("ReturnCount") // занятая блокировка и результат действия — два ранних выхода
    fun <T : Any> tryWithLock(key: Long, action: () -> T): T? {
        val connection = dataSource.connection
        try {
            if (!tryLock(connection, key)) {
                return null
            }
            return try {
                action()
            } finally {
                unlock(connection, key)
            }
        } finally {
            connection.close()
        }
    }

    private fun tryLock(connection: java.sql.Connection, key: Long): Boolean =
        connection.prepareStatement("SELECT pg_try_advisory_lock(?)").use { statement ->
            statement.setLong(1, key)
            statement.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
        }

    private fun unlock(connection: java.sql.Connection, key: Long) {
        connection.prepareStatement("SELECT pg_advisory_unlock(?)").use { statement ->
            statement.setLong(1, key)
            statement.executeQuery().use { rs -> rs.next() }
        }
    }
}
