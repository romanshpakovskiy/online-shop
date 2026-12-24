package com.example.shop.it.support

import java.net.JarURLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/**
 * Миграции Flyway двух приложений в интеграционном тесте лежат в общем classpath
 * (`shop-api` — каталог ресурсов, `operator-mock` — jar зависимости), и у обоих
 * модулей каталог `db/migration`. Чтобы Flyway каждого приложения видел только свои
 * файлы, тест копирует миграции нужного модуля во временный каталог и передаёт
 * `spring.flyway.locations=filesystem:…`. Исходники и настройки сервисов не меняются.
 */
internal object ItMigrations {

    private val root: Path by lazy { Files.createTempDirectory("shop-it-migrations") }

    private val locations = mutableMapOf<String, String>()

    @Synchronized
    fun location(name: String, marker: String): String = locations.getOrPut(name) {
        val target = Files.createDirectories(root.resolve(name))
        copyMigrations(target, marker)
        "filesystem:${target.toAbsolutePath()}"
    }

    private fun copyMigrations(target: Path, marker: String) {
        val resource = requireNotNull(ItMigrations::class.java.classLoader.getResource("db/migration/$marker")) {
            "Ресурс db/migration/$marker не найден в classpath теста"
        }
        when (resource.protocol) {
            "file" -> copyFromDirectory(Paths.get(resource.toURI()).parent, target)
            "jar" -> copyFromJar(resource, target)
            else -> error("Неожиданный источник миграций: $resource")
        }
    }

    private fun copyFromDirectory(source: Path, target: Path) {
        Files.list(source).use { files ->
            files.filter { isMigration(it.fileName.toString()) }.forEach { file ->
                val destination = target.resolve(file.fileName.toString())
                Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING)
                destination.toFile().deleteOnExit()
            }
        }
    }

    private fun copyFromJar(resource: java.net.URL, target: Path) {
        val connection = resource.openConnection() as JarURLConnection
        connection.jarFile.entries().asSequence()
            .filter { !it.isDirectory && it.name.startsWith("db/migration/") }
            .filter { it.name.removePrefix("db/migration/").let(::isMigration) }
            .forEach { entry ->
                val fileName = entry.name.removePrefix("db/migration/")
                val destination = target.resolve(fileName)
                connection.jarFile.getInputStream(entry).use { input ->
                    Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING)
                }
                destination.toFile().deleteOnExit()
            }
    }

    private fun isMigration(fileName: String): Boolean =
        fileName.startsWith("V") && fileName.endsWith(".sql") && '/' !in fileName
}
