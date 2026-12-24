# Сценарии проверки функциональности

Статус: передача T-12 · Дата: 2026-12-25
Связанные документы: [README.md](../README.md) · [SPEC.md](SPEC.md) · [TRACEABILITY.md](TRACEABILITY.md) · [architecture.md](architecture.md)

Автоматические проверки (`make check`) покрывают каждый критерий из [SPEC.md](SPEC.md); полная
таблица «критерий → тест» — в [TRACEABILITY.md](TRACEABILITY.md). Этот файл описывает ручные
сценарии на демо-стенде: как увидеть работу системы глазами покупателя и инженера, какие запросы
делать и какой результат считать правильным. Особое внимание — сверке в двух режимах: когда
вебхуки доставляются штатно (`webhook_drop=false`) и когда вебхук потерян (`webhook_drop=true`).

## 1. Подготовка стенда

Нужны Docker (с Compose), `make` и `curl` (для запросов ниже и демо-скриптов `make demo-*`).

```bash
cp .env.example .env   # необязательно: значения по умолчанию уже рабочие
make up                # первая сборка 15–30 минут, повторная — быстрая
```

Стенд готов, когда все четыре контейнера `healthy` (`docker compose ps`):

| Компонент | Адрес | Назначение |
|---|---|---|
| Интерфейс | <http://localhost:8088> | магазин для покупателя |
| `shop-api` | <http://localhost:8080> | API магазина, `/actuator/prometheus` |
| `operator-mock` | <http://localhost:8081> | мок оператора, API операций и `/admin/*` |
| PostgreSQL 18 | внутри сети Compose | базы `shop` и `operator` |

Демо-данные (профиль `demo`, миграции `V900` и `V901`):

- **Роман** — $100, два неоплаченных заказа по $80 (#1048 и #1049); в истории есть пополнение
  на $100, восстановленное сверкой (цикл №501).
- **Алиса** — $250, есть оплаченный и неоплаченные заказы и одно отклонённое пополнение.
- **Мария** — $75 и заказы, одно пополнение в обработке.

Покупатель выбирается в шапке интерфейса (кнопка-аватар справа вверху) или заголовком
`X-Customer-Id` в API (`roman`, `alice`, `maria`). На чистом стенде интерфейс по умолчанию
выбирает первого покупателя из списка — Алису; для сценариев с Романом переключитесь на него.
Суммы в API — в минорных единицах: `$20,00` = `2000`.

Сбросить демо к исходным данным (удаляет тома и все изменения):

```bash
make down && make up
```

Базовые переменные для примеров ниже:

```bash
SHOP=http://localhost:8080
OPERATOR=http://localhost:8081
```

## 2. Основной сценарий в интерфейсе

Проверяет AC-01, AC-02, AC-03, AC-09, AC-11, AC-12, AC-13 на демо-данных.

1. Откройте <http://localhost:8088> и переключитесь в шапке на **Романа** (аватар с инициалом
   «Р»; на чистом стенде первым выбран другой покупатель — Алиса). Плашка баланса показывает
   **$100,00**.
2. Перейдите **Баланс** (`/balance/top-up`). На шаге «Сумма и способ» введите, например, `25`
   (пресеты: $10, $25, $50, $100, $200; допустимо от $5 до $2 000). Справа видно «Сейчас на
   балансе $100,00» и «После подтверждения $125,00». Выберите способ (Apple Pay, G Pay или карта)
   и нажмите «Перейти к пополнению · $25,00».
3. На шаге «Оплата» нажмите «Пополнить · $25,00». Откроется «билет» статуса: этапы «Создан»,
   «Оплачен», «Подтверждение», «Зачислено» обновляются сами, без перезагрузки (AC-02, AC-13).
   Через несколько секунд (штатная задержка мока — 3 с) билет показывает «Зачислено», баланс в
   шапке — **$125,00**. В интерфейсе это обычное «Зачислено»; что источник — вебхук
   (`source=WEBHOOK`, `reconciliation_run_id=null`), подтверждает `GET /api/topups/{id}` или
   `make demo-reconcile` (AC-03).
4. Откройте **История** (`/balance/history`): сверху «Доступно $125,00», «В обработке $0,00»,
   «Восстановлено сверкой» — `1 · $100,00`; новое пополнение на $25,00 отмечено «Зачислено» и
   показывает остаток после операции **$125,00** (AC-08, AC-12).
5. Откройте **Заказы** (`/orders`), у заказа №1048 нажмите «Оплатить» → «Оплатить · $80,00».
   Заказ становится «Оплачен», баланс — **$45,00**, в истории появляется списание −$80,00 с
   остатком $45,00 (AC-09, AC-12).
6. Откройте заказ №1049 на $80,00 при балансе $45,00 — сразу видна панель «Недостаточно средств»
   с недостающей суммой **$35,00** и кнопкой «Пополнить на $35,00», ведущей на шаг пополнения с
   подставленной суммой (AC-11).

Проверка идемпотентности создания (AC-01) через API — на свежем стенде или с новым ключом:

```bash
KEY="demo-ac01-$(date +%s)"
for i in 1 2; do
  curl -sS -w '\nHTTP %{http_code}\n' -X POST "$SHOP/api/topups" \
    -H 'X-Customer-Id: roman' -H "Idempotency-Key: $KEY" \
    -H 'Content-Type: application/json' -d '{"amount_minor":500,"method":"CARD"}'
done
curl -sS "$SHOP/api/account" -H 'X-Customer-Id: roman'
```

Первый ответ — `201` с новым `id`, второй — `200` с тем же `id`; баланс и число пополнений
вырастают один раз.

## 3. Сверка: потеря вебхуков выключена и включена

Автономная проверка обоих режимов и позднего повтора одной командой:

```bash
make demo-reconcile
```

Скрипт сам выставляет и сбрасывает режимы сбоев, печатает итог по каждому шагу и завершается с
ненулевым кодом, если ожидание нарушено. Ниже — те же действия вручную через API.

### 3.1. Режим А — потеря вебхуков ВЫКЛЮЧЕНА (`webhook_drop=false`)

Обычная доставка: зачисляет вебхук, сверка не участвует.

```bash
curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
  -d '{"webhook_drop":false}'

# 1. Создать пополнение на $10,00 (1000 минорных) для Романа.
curl -sS -X POST "$SHOP/api/topups" \
  -H 'X-Customer-Id: roman' -H 'Idempotency-Key: demo-normal-1' \
  -H 'Content-Type: application/json' -d '{"amount_minor":1000,"method":"CARD"}'
# В ответе 201 и "id":"<ID>".

# 2. Подтвердить оплату.
curl -sS -X POST "$SHOP/api/topups/<ID>/confirm" -H 'X-Customer-Id: roman'

# 3. Опрашивать состояние (или смотреть «билет» в интерфейсе).
curl -sS "$SHOP/api/topups/<ID>" -H 'X-Customer-Id: roman'
```

Ожидаемый результат через несколько секунд:

- `GET /api/topups/<ID>` — `status=CREDITED`, `source=WEBHOOK`, `reconciliation_run_id=null`;
- баланс Романа в `GET /api/account` вырос ровно на 1000;
- в `GET /api/history` пополнение **не** помечено `restored: true`, остаток после него верный;
- в `GET /api/reconciliation/runs` после ближайшего планового цикла (раз в 20 с) для этого
  пополнения нет зачисления сверкой: цикл увидит операцию, но `TopupCreditor` вернёт «уже
  зачислено», источник и баланс не изменятся (AC-07);
- метрика `webhook_processed_total{result="ok"}` на `/actuator/prometheus` выросла.

Если плановый цикл сверки (раз в 20 с) совпадёт с моментом между `SUCCESS` оператора и обработкой
вебхука, источником станет `RECONCILIATION` — это допустимо (AC-06/AC-07): зачисление одно, баланс
и история согласованы, поздний вебхук ничего не меняет. Для чистого наблюдения AC-03 повторите на
следующем пополнении или запустите `make demo-reconcile` (скрипт сам повторяет попытку).

Проверить, что вебхук действительно прошёл через inbox:

```bash
curl -sS "$SHOP/actuator/prometheus" | grep -E 'webhook_(processed_total|inbox_pending)'
```

### 3.2. Режим Б — потеря вебхуков ВКЛЮЧЕНА (`webhook_drop=true`)

Оператор проводит платёж, но событие доставки помечается `DROPPED`; магазин должен восстановить
пополнение сверкой. Режим применяется к новым событиям после `PUT /admin/faults`.

```bash
curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
  -d '{"webhook_drop":true}'

# 1. Создать и подтвердить пополнение на $10,00.
curl -sS -X POST "$SHOP/api/topups" \
  -H 'X-Customer-Id: roman' -H 'Idempotency-Key: demo-lost-1' \
  -H 'Content-Type: application/json' -d '{"amount_minor":1000,"method":"CARD"}'
# "id":"<ID>"
curl -sS -X POST "$SHOP/api/topups/<ID>/confirm" -H 'X-Customer-Id: roman'

# 2. Дождаться SUCCESS у оператора (штатно ~3 с).
curl -sS "$OPERATOR/operator/operations/by-reference/<ID>"
# "status":"SUCCESS"

# 3. Убедиться, что доставка потеряна.
curl -sS "$OPERATOR/admin/deliveries?status=DROPPED"
# В items есть строка с "reference":"<ID>" и "status":"DROPPED".

# 4. Магазин ещё не получил подтверждение.
curl -sS "$SHOP/api/topups/<ID>" -H 'X-Customer-Id: roman'
# "status":"PROCESSING", "source":null, "reconciliation_run_id":null
```

Баланс при этом не изменился. Далее восстановление — одним из двух способов.

**Способ 1: плановая сверка (автоматически).** Подождите ближайший цикл: по умолчанию раз в 20
секунд (`reconciliation.interval`), обычно зачисление происходит в пределах 20 с после `SUCCESS`
оператора.

```bash
curl -sS "$SHOP/api/topups/<ID>" -H 'X-Customer-Id: roman'
# "status":"CREDITED", "source":"RECONCILIATION", "reconciliation_run_id":"<RUN>"

curl -sS "$SHOP/api/reconciliation/runs?limit=5"
# Запись с "id":"<RUN>", "trigger":"SCHEDULED", "status":"DONE", "credited":1, "error":null

curl -sS "$SHOP/api/reconciliation/restored"
# Содержит "topup_id":"<ID>", "amount_minor":1000, "reconciliation_run_id":"<RUN>"

curl -sS "$SHOP/api/history" -H 'X-Customer-Id: roman'
# Пополнение <ID> с "restored":true, номером цикла и временем; restored_30d вырос; баланс +1000
```

**Способ 2: кнопка «Проверить сейчас» (вручную).** На билете пополнения или через API:

```bash
curl -sS -X POST "$SHOP/api/topups/<ID>/refresh" -H 'X-Customer-Id: roman'
```

Ответ сразу `200` с `status=CREDITED`, `source=RECONCILIATION`, `reconciliation_run_id=<RUN>`; в
журнале `GET /api/reconciliation/runs` запись с `"trigger":"MANUAL"`. Повторный `refresh` раньше
чем через 2 секунды возвращает текущее состояние без нового обращения к оператору и не создаёт
второго зачисления. Если вызвать `refresh` до того, как оператор дошёл до `SUCCESS`, пополнение
останется `PROCESSING`.

**Поздний вебхук после восстановления (AC-07).**

```bash
curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
  -d '{"webhook_drop":false}'
curl -sS -X POST "$OPERATOR/admin/payments/<ID>/redeliver"
```

Мок отправит событие заново с новым `event_id`; магазин примет и обработает его (в
`/actuator/prometheus` вырастет `webhook_processed_total{result="ok"}`), но пополнение останется
`CREDITED` с источником `RECONCILIATION` и тем же `reconciliation_run_id`, баланс и число проводок
не изменятся. Тот же результат при `webhook_duplicate=true` (каждый вебхук доставляется дважды с
одним `event_id`) и при автоматическом повторе.

После проверки выключите режим сбоя:

```bash
curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
  -d '{"webhook_drop":false}'
```

### 3.3. Что считается правильным итогом сверки

| Проверка | `webhook_drop=false` | `webhook_drop=true` |
|---|---|---|
| Кто зачислил | вебхук (`source=WEBHOOK`) | сверка (`source=RECONCILIATION`) |
| Номер цикла | `reconciliation_run_id=null` | есть номер цикла |
| Журнал сверки | зачисления нет (только «уже зачислено») | `credited=1`, запуск `SCHEDULED` или `MANUAL` |
| История | обычная карточка «Зачислено» | карточка «Восстановлено сверкой», `restored_30d` вырос |
| Поздний повтор вебхука | повтор идемпотентен | баланс и источник не меняются, зачисление одно |
| Инвариант баланса | баланс = сумме операций истории | то же |

## 4. Режимы сбоев мока (NFR-06)

Все режимы читаются и частично меняются через `GET/PUT /admin/faults`; отсутствующие поля не
меняются, `null` у задержки возвращает штатное значение, `false` выключает режим. После проверок
сбросьте:

```bash
curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
  -d '{"confirm_delay_ms":null,"webhook_delay_ms":null,"webhook_drop":false,"webhook_duplicate":false,"hold_delivery":false}'
```

| Режим | Как включить | Что наблюдать |
|---|---|---|
| `confirm_delay_ms` | `{"confirm_delay_ms":5000}` | После `confirm` пополнение остаётся в обработке; «билет» показывает этап «Подтверждение» и обновляется сам, когда оператор завершит платёж (AC-02) |
| `webhook_delay_ms` | `{"webhook_delay_ms":3000}` | Доставка приходит со случайной задержкой до 3 с; пополнение ждёт `PROCESSING`, затем зачисляется (обычно вебхуком, `source=WEBHOOK`; если плановая сверка успела раньше — `source=RECONCILIATION`, зачисление всё равно одно) |
| `webhook_drop` | `{"webhook_drop":true}` | Событие помечено `DROPPED`, магазин не получает вебхук; восстанавливает сверка — см. §3.2 |
| `webhook_duplicate` | `{"webhook_duplicate":true}` | Каждое событие доставляется дважды с одним `event_id`; в inbox одна строка, одно зачисление, баланс не меняется (AC-07) |
| `hold_delivery` | `{"hold_delivery":true}` | Доставки копятся `QUEUED` в `GET /admin/deliveries?status=QUEUED`; `POST /admin/dispatch/flush` выпускает пачку и снимает удержание (NFR-01) |

Отказ платежа администратором: `POST /admin/payments/<ID>/fail` переводит активный платёж в
`FAILED` и доставляет `payment.failed`; пополнение становится `FAILED` с `failure_reason=DECLINED`,
баланс не меняется (AC-04). Повторная доставка после восстановления —
`POST /admin/payments/<ID>/redeliver`.

### 4.1. Магазин недоступен и перезапуск (NFR-02, NFR-06)

Проверяет повтор доставки с нарастающей паузой, пока магазин остановлен, и доставку после старта.
Важно остановить магазин до того, как оператор завершит платёж: тогда плановая сверка не успеет
зачислить пополнение раньше доставки.

1. Включите удержание доставок и задержку подтверждения, чтобы успеть остановить магазин:

   ```bash
   curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
     -d '{"hold_delivery":true,"confirm_delay_ms":10000}'
   ```

2. Создайте и подтвердите пополнение для Романа (`POST /api/topups` с новым ключом и
   `POST /api/topups/<ID>/confirm`), затем сразу остановите магазин:
   `docker compose stop shop-api`. Подтверждение только регистрирует оплату у оператора и сразу
   отвечает `200`; оператор завершит платёж примерно через 10 секунд уже без магазина.
3. Дождитесь `status=SUCCESS` у оператора (`GET /operator/operations/by-reference/<ID>`).
   Доставка при этом лежит в очереди из-за `hold_delivery`:
   `GET /admin/deliveries?status=QUEUED`. Выпустите её:
   `curl -sS -X POST "$OPERATOR/admin/dispatch/flush"`.
4. Пока магазин остановлен, наблюдайте `GET /admin/deliveries?status=QUEUED`: у строки с вашей
   ссылкой растут `attempts`, а пауза до `next_attempt_at` увеличивается (1 → 2 → 4 … до 10 с).
   В базе магазина пополнение остаётся `PROCESSING` — зачислять его некому: магазин не принимает
   вебхуки и не запускает сверку.
5. Запустите магазин: `docker compose start shop-api`. Следующая попытка доставки произойдёт не
   позже чем через 10 с (пауза backoff), а первый плановый цикл сверки — через 20 с после старта,
   поэтому обычно доставка успевает раньше. Дождитесь, пока строка станет `DELIVERED`, а
   пополнение — `CREDITED`; проверьте `GET /api/topups/<ID>` и баланс: он вырос ровно на сумму
   пополнения (одна проводка). Если по времени сверка всё же успела раньше доставки, источник
   будет `RECONCILIATION` — это допустимо: зачисление одно, поздний вебхук ничего не меняет.
6. Сбросьте режимы сбоев:

   ```bash
   curl -sS -X PUT "$OPERATOR/admin/faults" -H 'Content-Type: application/json' \
     -d '{"confirm_delay_ms":null,"webhook_delay_ms":null,"webhook_drop":false,"webhook_duplicate":false,"hold_delivery":false}'
   ```

Состояние inbox, доставок и сверки хранится в PostgreSQL, поэтому перезапуск `shop-api`
(`docker compose restart shop-api`) не теряет принятые события и не блокирует сверку; это
проверяют `RestartIT` и `ShopOutageIT`.

## 5. Одновременные оплаты (AC-10)

На свежем демо-стенде (`make down && make up`) у Романа $100 и два заказа по $80:

```bash
make demo-concurrent
```

Скрипт отправляет два запроса оплаты одновременно (разные `Idempotency-Key` на заказы #1048 и
#1049) и проверяет: ровно один ответ `201`, второй — `409 INSUFFICIENT_FUNDS` с
`missing_minor=6000`; баланс становится `2000` ($20,00); один заказ `PAID`, второй остаётся
`NEW`; доступный баланс в истории совпадает с балансом счёта. На изменённом стенде скрипт
остановится с подсказкой перезапустить демо. Автоматическая проверка с общим барьером и 20
раундами — `OrderPaymentIT`/`PaymentApiTest`.

## 6. Наблюдаемость (NFR-05)

```bash
curl -sS "$SHOP/actuator/prometheus" | grep -E \
  '^(webhook_inbox_pending|webhook_inbox_oldest_age_seconds|webhook_processed_total|reconciliation_runs_total|reconciliation_stale_runs_total|reconciliation_credited_total|reconciliation_expired_total|payments_declined_total)'
curl -sS "$OPERATOR/actuator/prometheus" | grep '^deliveries_exhausted_total'
make logs
```

- Когда обработка inbox удерживается (режим `hold_delivery`, §4, или всплеск из `BurstIT`),
  `webhook_inbox_pending` и `webhook_inbox_oldest_age_seconds` показывают размер и возраст
  очереди inbox.
- После каждого цикла сверки растёт `reconciliation_runs_total{result="done"}`; восстановление —
  `reconciliation_credited_total`; отказ оплаты из-за нехватки средств —
  `payments_declined_total`.
- В логах `make logs` у строк операций есть `topup_id`, `event_id` или `run_id`; секреты не
  печатаются. Порядок разбора инцидентов — `docs/architecture.md`, §13.

## 7. Полная автоматическая проверка

```bash
make check
```

Запускает unit-тесты и detekt обоих Spring Boot-модулей, интеграционные сценарии на PostgreSQL 18
в Testcontainers (20 тестов, каждый завершается проверкой инварианта баланса) и `web/` (типы,
линтер, тесты). Нужны JDK 21, Node 22+, pnpm 12.18.0 и Docker. Тот же `make check` выполняет
GitHub Actions на каждом PR и push в `main` ([docs/CI.md](CI.md)).
