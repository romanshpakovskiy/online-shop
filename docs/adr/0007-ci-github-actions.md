# ADR-0007. CI: GitHub Actions запускает `make check`

Статус: принято 24.12.2026 · Дата: 2026-12-24 · Критерии: NFR-04

## Контекст

По ADR-0006 проверка проекта — одна команда `make check`: тесты и detekt обоих Gradle-модулей,
интеграционные сценарии на Testcontainers и проверки `web/` (pnpm). Её запускали только вручную;
в `docs/DECISIONS.md` сборка и тесты в CI были вынесены за рамки. Для pre-merge проверок PR в `main`
нужен воспроизводимый запуск той же команды на стороне GitHub без секретов и без дублирования логики
проверок в YAML.

## Решение

- Workflow `.github/workflows/check.yml` в GitHub Actions запускается на `pull_request` в `main`
  и на `push` в `main`, с `concurrency` и отменой устаревших PR-запусков, `timeout-minutes: 30` и
  минимальными правами `contents: read`.
- Один job с именем `check` на `ubuntu-latest`; он становится обязательной проверкой ветки `main`.
- Шаги только готовят окружение: Temurin JDK 21 (`actions/setup-java`, кеш Gradle), Node 22 и
  pnpm 12.18.0 (`pnpm/action-setup` + `actions/setup-node`, кеш pnpm store по `web/pnpm-lock.yaml`),
  затем `make check`. Testcontainers в интеграционных тестах использует Docker, уже доступный на
  `ubuntu-latest`; дополнительных переменных и секретов нет.
- Настройка branch protection (required status check `check`, запрет merge при красных проверках)
  выполняется вручную по инструкции `docs/CI.md`: workflow не меняет настройки репозитория.

## Альтернативы

| Вариант | Почему отклонён |
|---|---|
| Отдельные jobs для backend и frontend | Быстрее, но состав проверок начинает расходиться с `make check`; нужны два обязательных check вместо одного |
| Дублировать команды Gradle/pnpm прямо в YAML | Ломает правило «одна команда проверки» из `AGENTS.md` и `Makefile` |
| Запускать только unit-тесты без Testcontainers | Пропускает интеграционные сценарии и NFR-03; Docker на runner доступен |
| Автоматически включать branch protection из workflow | Требует токена с правами администрирования и секрета; по решению пользователя настройка остаётся ручной |

## Последствия

- Каждый PR в `main` и каждый push в `main` проверяются той же командой, что и локально; после
  включения branch protection красный `check` блокирует merge.
- Первый запуск на новом PR дольше локального из-за скачивания зависимостей; кеши Gradle и pnpm
  ускоряют повторные запуски.
- Если включить merge queue, в workflow нужно добавить триггер `merge_group` (описано в `docs/CI.md`).
- Секреты не требуются; логи не содержат секретов.
