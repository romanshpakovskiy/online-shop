package com.example.operatormock.support

import com.example.operatormock.OperatorMockApplication
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.web.client.RestClient

/**
 * Приложение мока в тесте: свой контекст на порту 0, свои настройки,
 * поверх одной общей базы Testcontainers (ADR-0006: перезапуск — закрытие
 * и новый запуск контекста на той же базе).
 */
class MockApp private constructor(private val context: ConfigurableApplicationContext) : AutoCloseable {

    val port: Int = requireNotNull((context as WebServerApplicationContext).webServer).port

    val api: OperatorApi = OperatorApi(
        RestClient.builder().baseUrl("http://127.0.0.1:$port").build(),
    )

    override fun close() {
        context.close()
    }

    companion object {

        /** Запускает мок; пары ключ-значение передаются как аргументы командной строки. */
        fun start(vararg config: Pair<String, String>): MockApp {
            val base = mapOf(
                "server.port" to "0",
                "spring.datasource.url" to SharedPostgres.jdbcUrl,
                "spring.datasource.username" to SharedPostgres.username,
                "spring.datasource.password" to SharedPostgres.password,
            )
            val args = (base + config.toMap()).map { (key, value) -> "--$key=$value" }
            return MockApp(SpringApplicationBuilder(OperatorMockApplication::class.java).run(*args.toTypedArray()))
        }
    }
}
