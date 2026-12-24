# Проверка и демо-стенд (ADR-0006).
#   make check  — тесты и статический анализ обоих сервисов, интеграционные сценарии,
#                 затем проверки интерфейса (web/ — задача T-04).
#   make up     — демо на Docker: http://localhost:8088
# Первая сборка долгая: дистрибутив Gradle и зависимости скачиваются; повторные — быстрые.
SHELL := /bin/sh

.PHONY: check up down logs demo-reconcile demo-concurrent

check:
	./gradlew check integrationTest
	@if [ ! -f web/package.json ]; then \
		echo "make check: web/ ещё нет — каркас интерфейса появится в задаче T-04, проверки интерфейса пропущены."; \
	else \
		echo "make check: проверки интерфейса (web/)"; \
		pnpm -C web install --frozen-lockfile && \
		pnpm -C web check && \
		pnpm -C web lint && \
		pnpm -C web test; \
	fi

up:
	@if [ ! -f web/package.json ]; then \
		echo "make up: web/ ещё нет (задача T-04) — поднимаю postgres, shop-api, operator-mock."; \
		docker compose up -d --build postgres shop-api operator-mock; \
	else \
		docker compose up -d --build; \
	fi

down:
	docker compose down -v

logs:
	docker compose logs -f --tail=200

demo-reconcile:
	./scripts/demo-reconcile.sh

demo-concurrent:
	./scripts/demo-concurrent.sh
