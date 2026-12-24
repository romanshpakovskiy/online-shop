plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.detekt)
}

group = "com.example.shop"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        // JDK 21 по ADR-0006; если на машине его нет, подтянет foojay-резолвер.
        languageVersion = JavaLanguageVersion.of(21)
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xjsr305=strict",
            "-Xannotation-default-target=param-property",
            "-Xemit-jvm-type-annotations",
        )
    }
}

// Версии всех библиотек даёт BOM Spring Boot через platform(): ограничения действуют
// только на конфигурации зависимостей и не трогают classpath detekt, который обязан
// остаться на Kotlin, под которым detekt собран (см. ADR-0006 и detekt compatibility).
dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    // Тестовая база с Testcontainers (T-02): один контейнер PostgreSQL 18 на все тесты;
    // версий нет — их даёт BOM Spring Boot (Testcontainers 2.x: артефакты с префиксом testcontainers-).
    // Этой базой пользуются T-05, T-07, T-08.
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Правила detekt: по умолчанию, с точечными отступлениями и обоснованиями в файле конфигурации.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("$projectDir/config/detekt/detekt.yml"))
}

// Интеграционные тесты (ADR-0006): PostgreSQL в Testcontainers, оба приложения в JVM теста.
// Мок оператора попадает в тестовый classpath как зависимость модуля.
val integrationTest = sourceSets.create("integrationTest")

configurations["integrationTestImplementation"].extendsFrom(configurations["testImplementation"])
configurations["integrationTestRuntimeOnly"].extendsFrom(configurations["testRuntimeOnly"])

dependencies {
    "integrationTestImplementation"(project(":operator-mock"))
}

// Интеграционный source set собственного main-вывода не получает автоматически
// (в отличие от test): оба приложения в JVM теста стартуют из классов и ресурсов
// своих модулей — shop-api из main, operator-mock из зависимости выше.
integrationTest.apply {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Интеграционные сценарии на настоящей PostgreSQL и настоящем моке оператора."
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
    shouldRunAfter(tasks.test)
    testLogging {
        events("passed", "skipped", "failed")
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
