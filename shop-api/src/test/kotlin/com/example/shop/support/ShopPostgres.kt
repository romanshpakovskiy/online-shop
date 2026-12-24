package com.example.shop.support

import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Один контейнер PostgreSQL 18 на все тесты JVM: поднимается при первом обращении
 * и живёт до конца прогона, остановкой занимается Testcontainers. Параметры доступа
 * подставляются в Spring через `@DynamicPropertySource` в [IntegrationTestBase].
 * Этой тестовой базой пользуются T-05, T-07 и T-08.
 */
object ShopPostgres {

    val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(DockerImageName.parse("postgres:18-alpine"))
            .withDatabaseName("shop")
            .withUsername("app")
            .withPassword("app")
            .also { it.start() }
    }
}
