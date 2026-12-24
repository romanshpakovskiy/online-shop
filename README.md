# online-shop

Описание проекта будет добавлено позже.

## Начало работы

Инструкция по запуску появится вместе с первым кодом.

## Проверка и CI

Полная проверка проекта — одна команда:

```bash
make check
```

Она запускает тесты и detekt обоих Gradle-модулей, интеграционные сценарии на Testcontainers и
проверки `web/` (`pnpm`). Нужны JDK 21, Docker, Node 22 и pnpm 12.18.0.

Тот же `make check` выполняется в GitHub Actions для каждого PR в `main` и каждого push в `main`
(`.github/workflows/check.yml`, job `check`). Как включить обязательную проверку и защиту ветки
`main`, описано в [docs/CI.md](docs/CI.md), решение — в
[ADR-0007](docs/adr/0007-ci-github-actions.md).
