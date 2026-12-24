# Критерий → тест

Статус: заполнено по итогам T-12 · Дата: 2026-12-25
Критерии: [SPEC.md](SPEC.md) · План: [PLAN.md](PLAN.md) · Ручные сценарии: [SCENARIOS.md](SCENARIOS.md) ·
Журнал: `.dev-agents/work/2026-12-23-payment-reconciliation.md`

Одна строка на критерий: идентификатор, суть, тест (путь и имя), задача и статус. Автоматические
проверки запускаются одной командой `make check`. Ручные сценарии на демо-стенде описаны в
[SCENARIOS.md](SCENARIOS.md).

| Критерий | Суть | Тест | Задача | Статус |
|---|---|---|---|---|
| AC-01 | Создание пополнения идемпотентно | `shop-api/src/test/kotlin/com/example/shop/topups/api/TopupApiTest.kt` — `AC-01 — повтор ключа не создаёт второе пополнение`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/TopupFlowIT.kt` — `AC-01 — повтор ключа не создаёт второе пополнение` | T-05, T-10 | покрыт |
| AC-02 | Экран состояния платежа обновляется автоматически | `web/src/features/topup/useTopupPolling.test.tsx` — `AC-02 — билет опрашивает статус до конечного состояния и останавливается`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/TopupFlowIT.kt` — `AC-02 — опрос состояния получает новый этап по ETag и 304 без изменений` | T-09 (интерфейс), T-05, T-10 (сервер) | покрыт |
| AC-03 | Вебхук зачисляет с источником «вебхук» без сверки | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `AC-03 — вебхук зачисляет с источником «вебхук», сверка не участвует`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/TopupFlowIT.kt` — `AC-03 — вебхук зачисляет с источником «вебхук», сверка не участвует`; `WebhookEndpointIT.kt` — `AC-03 — вебхук с верной подписью зачисляет, неверная подпись отклоняется без записи` | T-05, T-10 | покрыт |
| AC-04 | Отказ оператора ставит «Не прошло», баланс не меняется | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `AC-04 — отказ оператора ставит «Не прошло», баланс не меняется`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/TopupFlowIT.kt` — `AC-04 — отказ оператора ставит «Не прошло», баланс не меняется` | T-05, T-10 | покрыт |
| AC-05 | Оба канала сведений в моке: вебхуки и API операций | `operator-mock/src/test/kotlin/com/example/operatormock/OperationsApiTest.kt` — `AC-05 — операции доступны списком за период и по идентификатору и ссылке`; доставка вебхуков — `WebhookDeliveryTest.kt`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/TopupFlowIT.kt` — `AC-05 — оба канала мока дают согласованные сведения о платеже` | T-03, T-10 | покрыт |
| AC-06 | Сверка восстанавливает пропущенное пополнение и записывает цикл | `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `AC-06 — сверка восстанавливает пропущенное пополнение и записывает цикл`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/ReconciliationIT.kt` — `AC-06 — сверка восстанавливает пропущенное пополнение и записывает цикл`, `AC-06 — ручная проверка «Проверить сейчас» зачисляет пополнение запуском MANUAL`, `AC-06 — повторная ручная проверка сверх лимита не обращается к оператору` | T-07, T-10 | покрыт |
| AC-07 | Поздний или повторный вебхук не меняет баланс и источник; поздний успех после «Не прошло» зачисляется | `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `AC-07 — поздний и повторный вебхук не меняют баланс и источник`; `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `AC-07 — поздний успех после «Не прошло» зачисляется`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/ReconciliationIT.kt` — `AC-07 — потерянный во время перезапуска вебхук восстановлен сверкой, поздний повтор не меняет баланс`, `WebhookEndpointIT.kt` — `AC-07 — подписанные события не по порядку и повторно не меняют зачисленный баланс` | T-05 (вебхук), T-07 (сверка), T-10 | покрыт |
| AC-08 | Восстановленные операции видны в истории и помечены | `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `AC-08 — восстановленные доступны списком с номером цикла и временем`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/ReconciliationIT.kt` — `AC-08 — восстановленные доступны списком с номером цикла и временем`; `web/src/pages/history/HistoryPage.test.tsx` — `AC-12 — восстановленные помечены, остаток после операции виден на телефоне` | T-07 (API/журнал), T-09 (интерфейс), T-10 | покрыт |
| AC-09 | Оплата заказа с баланса списывает и идемпотентна по ключу | `shop-api/src/test/kotlin/com/example/shop/payments/api/PaymentApiTest.kt` — `AC-09 — оплата списывает, повтор ключа не списывает второй раз`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/OrderPaymentIT.kt` — `AC-09 — оплата списывает, повтор ключа не списывает второй раз` | T-08, T-10 | покрыт |
| AC-10 | Две одновременные оплаты: ровно одна успешна | `shop-api/src/test/kotlin/com/example/shop/payments/api/PaymentApiTest.kt` — `AC-10 — две одновременные оплаты — ровно одна успешна` (барьер, 20 раундов); `shop-api/src/integrationTest/kotlin/com/example/shop/it/OrderPaymentIT.kt` — `AC-10 — две одновременные оплаты, ровно одна успешна` | T-08, T-10 | покрыт |
| AC-11 | Отказ из-за нехватки средств: причина, недостающая сумма, пополнение | `shop-api/src/test/kotlin/com/example/shop/payments/api/PaymentApiTest.kt` — `AC-11 — в обработке не входит в доступное, недостающая сумма верна`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/OrderPaymentIT.kt` — `AC-11 — в обработке не входит в доступное, недостающая сумма верна`; `web/src/pages/orders/OrderPayPage.test.tsx` — `AC-11 — панель нехватки считает недостающую сумму` | T-08 (сервер), T-09 (интерфейс), T-10 | покрыт |
| AC-12 | История показывает доступно, в обработке, операции и остаток после | `shop-api/src/test/kotlin/com/example/shop/history/api/HistoryApiTest.kt` — `AC-12 — история показывает остаток после каждой операции`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/HistoryIT.kt` — `AC-12 — история показывает остаток после каждой операции`; `web/src/pages/history/HistoryPage.test.tsx` — `AC-12 — восстановленные помечены, остаток после операции виден на телефоне` | T-08 (сервер), T-09 (интерфейс), T-10 | покрыт |
| AC-13 | Платёжная страница по варианту 4 «Платёжный тикет» | `web/src/features/topup/ticketStages.test.ts` — `AC-13 — этапы билета строятся из времени создания, оплаты и зачисления`; `web/src/pages/topup/TopupPage.test.tsx` — шаги, превью, идемпотентность; `TicketStep.test.tsx` — спиннер и ручная проверка | T-09 (экраны), T-04 (каркас) | покрыт (интерфейс) |
| NFR-01 | Всплеск: 1000 вебхуков приняты и очередь разобрана не дольше 30 секунд | `shop-api/src/integrationTest/kotlin/com/example/shop/it/BurstIT.kt` — `NFR-01 — 1000 вебхуков: все приняты, очередь разобрана не дольше 30 секунд, инвариант цел`; режим `hold_delivery` — `operator-mock/src/test/kotlin/com/example/operatormock/FaultModesTest.kt` | T-11 | покрыт |
| NFR-02 | Принятое событие переживает перезапуск; прерванный цикл сверки не блокирует следующий | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `NFR-02 — событие в inbox обрабатывается воркером без участия запроса`; `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `NFR-02 — цикл, прерванный перезапуском, не блокирует сверку`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/RestartIT.kt` — `NFR-02 — перезапуск между приёмом и обработкой завершает обработку без двойного зачисления`; `ReconciliationIT.kt` — флагманский AC-07 с перезапуском | T-05 (механика inbox), T-07 (сверка), T-10/T-11 (перезапуск) | покрыт |
| NFR-03 | Инвариант баланса после каждого сценария | `shop-api/src/integrationTest/kotlin/com/example/shop/it/support/BalanceInvariant.kt`; `assertBalanceInvariant()` в конце каждого из 20 интеграционных тестов (`TopupFlowIT`, `ReconciliationIT`, `OrderPaymentIT`, `HistoryIT`, `WebhookEndpointIT`, `BurstIT`, `RestartIT`, `ShopOutageIT`, `MetricsIT`) | T-10, T-11 | покрыт |
| NFR-04 | Запуск и воспроизведение: одна команда, README, мок заменяем | `make up` (Docker Compose; демо-данные — `shop-api/src/main/resources/db/seed/V900__demo_data.sql`, `V901__catalog_and_demo_data.sql`, их согласованность проверяет `shop-api/src/test/kotlin/com/example/shop/demo/DemoSeedTest.kt`), `make check` (одна команда проверки), `make demo-reconcile`, `make demo-concurrent`; ручной проход — [README.md](../README.md) и [SCENARIOS.md](SCENARIOS.md) | T-01, T-12 | покрыт (команды и ручной проход README) |
| NFR-05 | Метрики очереди inbox, сверки и отказов отражают сценарий | `shop-api/src/integrationTest/kotlin/com/example/shop/it/MetricsIT.kt` — `NFR-05 — метрики очереди, сверки и отказов отражают сценарий`; `WebhookInboxMetrics.kt` — `webhook_inbox_pending`, `webhook_inbox_oldest_age_seconds` | T-11 | покрыт |
| NFR-06 | Каждый режим сбоев мока меняет поведение доставки | `operator-mock/src/test/kotlin/com/example/operatormock/FaultModesTest.kt` — `NFR-06 — каждый режим меняет поведение доставки — confirm_delay_ms / webhook_delay_ms / webhook_drop / webhook_duplicate / hold_delivery` (по тесту на режим); admin API — `AdminEndpointsTest.kt`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/ShopOutageIT.kt` — `NFR-06 — пока магазин недоступен, доставки повторяются с нарастающей паузой и доходят после старта` | T-06, T-11 | покрыт |

## Интеграционные сценарии T-10 и T-11

`shop-api/src/integrationTest/kotlin/com/example/shop/it/` на настоящей PostgreSQL и настоящем моке
оператора (20 тестов, у каждого в конце `assertBalanceInvariant()`):

- `TopupFlowIT` — AC-01, AC-02, AC-03, AC-04, AC-05;
- `ReconciliationIT` — AC-06 (автоцикл, ручная проверка, лимит), AC-07 (флагманская проверка
  `AC-07 — потерянный во время перезапуска вебхук восстановлен сверкой, поздний повтор не меняет
  баланс`), AC-08;
- `OrderPaymentIT` — AC-09, AC-10, AC-11;
- `HistoryIT` — AC-12;
- `WebhookEndpointIT` — AC-03 (подпись), AC-07 (события не по порядку и повторы);
- `BurstIT` — NFR-01; `RestartIT` — NFR-02; `ShopOutageIT` — NFR-06; `MetricsIT` — NFR-05.

## Ручные сценарии

Подробные шаги, запросы `curl` и ожидаемые ответы — в [SCENARIOS.md](SCENARIOS.md):

| Критерии | Сценарий |
|---|---|
| AC-01, AC-02, AC-03, AC-09, AC-11, AC-12, AC-13 | §2 «Основной сценарий в интерфейсе» (включая повтор ключа для AC-01) |
| AC-03, AC-06, AC-07, AC-08 (сверка) | §3: режим А (`webhook_drop=false`), режим Б (`webhook_drop=true`), поздний повтор; `make demo-reconcile` |
| AC-04, AC-07, NFR-01, NFR-02, NFR-06 | §4 «Режимы сбоев мока» и §4.1 «Магазин недоступен и перезапуск» |
| AC-10 | §5 «Одновременные оплаты», `make demo-concurrent` |
| NFR-05 | §6 «Наблюдаемость» |
| NFR-03, NFR-04 | §1 «Подготовка стенда», §7 «Полная автоматическая проверка» |
