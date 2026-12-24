# syntax=docker/dockerfile:1
# Общий образ для обоих Spring Boot-модулей (ADR-0006). Сборка через ARG MODULE:
#   docker build --build-arg MODULE=shop-api       -f docker/Dockerfile.java .
#   docker build --build-arg MODULE=operator-mock  -f docker/Dockerfile.java .
# Первая сборка долгая: скачивает дистрибутив Gradle и зависимости. Повторные — быстрые:
# кэш BuildKit хранит ~/.gradle между сборками.

########## Этап 1: сборка bootJar ##########
FROM eclipse-temurin:21-jdk-noble AS build
ARG MODULE
ENV GRADLE_USER_HOME=/gradle-home
WORKDIR /workspace

# Файлы сборки и исходники модулей: MultiProject целиком, чтобы Gradle сконфигурировался.
# gradle/ копируется каталогом: структура gradle/libs.versions.toml и gradle/wrapper/ важна.
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradlew gradlew.bat ./
COPY gradle/ gradle/
COPY shop-api/ shop-api/
COPY operator-mock/ operator-mock/

# Кэш зависимостей и дистрибутива Gradle — в cache mount BuildKit.
# bootJar без тестов и анализа: make check запускает их отдельно.
RUN chmod +x gradlew \
 && ./gradlew --no-daemon ":${MODULE}:bootJar" \
 && find "${MODULE}/build/libs" -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/app.jar \;

########## Этап 2: запуск не от root ##########
FROM eclipse-temurin:21-jre-noble AS runtime
ARG MODULE
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --create-home --shell /usr/sbin/nologin spring
WORKDIR /app
COPY --from=build /workspace/app.jar /app/app.jar
USER spring
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
