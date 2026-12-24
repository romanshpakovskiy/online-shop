# Критерий → тест

Статус: ведётся по мере готовности задач · Дата: 2026-12-24
Критерии: [SPEC.md](SPEC.md) · План: [PLAN.md](PLAN.md) · Журнал: `.dev-agents/work/2026-12-23-payment-reconciliation.md`

Одна строка на критерий: идентификатор, суть, тест (путь и имя), задача и статус. Строки добавляются
по мере закрытия критериев.

| Критерий | Суть | Тест | Задача | Статус |
|---|---|---|---|---|
| AC-02 | Экран состояния платежа обновляется автоматически | `web/src/features/topup/useTopupPolling.test.tsx` — `AC-02 — билет опрашивает статус до конечного состояния и останавливается` | T-09 (интерфейс), T-05 (сервер) | покрыт (интерфейс) |
| AC-05 | Оба канала сведений в моке: вебхуки и API операций | `operator-mock/src/test/kotlin/com/example/operatormock/OperationsApiTest.kt` — `AC-05 — операции доступны списком за период и по идентификатору и ссылке`; доставка вебхуков — `WebhookDeliveryTest.kt` | T-03 | покрыт |
| AC-08 | Восстановленные операции видны в истории и помечены | `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `AC-08 — восстановленные доступны списком с номером цикла и временем`; `web/src/pages/history/HistoryPage.test.tsx` — `AC-12 — восстановленные помечены, остаток после операции виден на телефоне` | T-07 (API/журнал), T-09 (интерфейс) | покрыт |
| AC-09 | Оплата заказа с баланса списывает и идемпотентна по ключу | `shop-api/src/test/kotlin/com/example/shop/payments/api/PaymentApiTest.kt` — `AC-09 — оплата списывает, повтор ключа не списывает второй раз` | T-08 | покрыт |
| AC-10 | Две одновременные оплаты: ровно одна успешна | `shop-api/src/test/kotlin/com/example/shop/payments/api/PaymentApiTest.kt` — `AC-10 — две одновременные оплаты: ровно одна успешна` (барьер, 20 раундов) | T-08 | покрыт |
| AC-11 | Отказ из-за нехватки средств: причина, недостающая сумма, пополнение | `shop-api/src/test/kotlin/com/example/shop/payments/api/PaymentApiTest.kt` — `AC-11 — в обработке не входит в доступное, недостающая сумма верна`; `web/src/pages/orders/OrderPayPage.test.tsx` — `AC-11 — панель нехватки считает недостающую сумму` | T-08 (сервер), T-09 (интерфейс) | покрыт |
| AC-12 | История показывает доступно, в обработке, операции и остаток после | `shop-api/src/test/kotlin/com/example/shop/history/api/HistoryApiTest.kt` — `AC-12 — история показывает остаток после каждой операции`; `web/src/pages/history/HistoryPage.test.tsx` — `AC-12 — восстановленные помечены, остаток после операции виден на телефоне` | T-08 (сервер), T-09 (интерфейс) | покрыт |
| AC-13 | Платёжная страница по варианту 4 «Платёжный тикет» | `web/src/features/topup/ticketStages.test.ts` — `AC-13 — этапы билета строятся из времени создания, оплаты и зачисления`; `web/src/pages/topup/TopupPage.test.tsx` — шаги, превью, идемпотентность | T-09 (экраны), T-04 (каркас) | покрыт (интерфейс) |
| NFR-06 | Каждый режим сбоев мока меняет поведение доставки | `operator-mock/src/test/kotlin/com/example/operatormock/FaultModesTest.kt` — `NFR-06 — каждый режим меняет поведение доставки — confirm_delay_ms / webhook_delay_ms / webhook_drop / webhook_duplicate / hold_delivery`; admin API — `AdminEndpointsTest.kt` | T-06 | покрыт |
| AC-01 | Создание пополнения идемпотентно | `shop-api/src/test/kotlin/com/example/shop/topups/api/TopupApiTest.kt` — `AC-01 — повтор ключа не создаёт второе пополнение` | T-05 | покрыт |
| AC-03 | Вебхук зачисляет с источником «вебхук» без сверки | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `AC-03 — вебхук зачисляет с источником «вебхук», сверка не участвует` | T-05 | покрыт |
| AC-04 | Отказ оператора ставит «Не прошло», баланс не меняется | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `AC-04 — отказ оператора ставит «Не прошло», баланс не меняется` | T-05 | покрыт |
| AC-07 | Поздний или повторный вебхук не меняет баланс и источник; поздний успех после «Не прошло» зачисляется | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `AC-07 — поздний успех после «Не прошло» зачисляется`; `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `AC-07 — поздний и повторный вебхук не меняют баланс и источник` | T-05 (вебхук), T-07 (сверка) | покрыт |
| NFR-02 | Принятое событие переживает перезапуск; прерванный цикл сверки не блокирует следующий | `shop-api/src/test/kotlin/com/example/shop/webhook/WebhookFlowTest.kt` — `NFR-02 — событие в inbox обрабатывается воркером без участия запроса`; `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `NFR-02 — цикл, прерванный перезапуском, не блокирует сверку`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/ReconciliationIT.kt` — флагманский AC-07 с перезапуском | T-05 (механика inbox), T-07 (сверка), T-10/T-11 (перезапуск) | покрыт (механика) |
| AC-06 | Сверка восстанавливает пропущенное пополнение и записывает цикл | `shop-api/src/test/kotlin/com/example/shop/reconciliation/ReconciliationFlowTest.kt` — `AC-06 — сверка восстанавливает пропущенное пополнение и записывает цикл`; `shop-api/src/integrationTest/kotlin/com/example/shop/it/ReconciliationIT.kt` — `AC-06 — сверка восстанавливает пропущенное пополнение и записывает цикл`, ручная проверка и лимит | T-07, T-10 | покрыт |
| NFR-03 | Инвариант баланса после каждого сценария | `shop-api/src/integrationTest/kotlin/com/example/shop/it/support/BalanceInvariant.kt`; `assertBalanceInvariant()` в конце каждого из 16 тестов `TopupFlowIT`, `ReconciliationIT`, `OrderPaymentIT`, `HistoryIT`, `WebhookEndpointIT` | T-10 | покрыт |

Интеграционные сценарии T-10 на настоящей PostgreSQL и настоящем моке оператора
(`shop-api/src/integrationTest/kotlin/com/example/shop/it/`): `TopupFlowIT` — AC-01, AC-02, AC-03,
AC-04, AC-05; `ReconciliationIT` — AC-06 (автоцикл, ручная проверка, лимит), AC-07 (флагманская
проверка: `AC-07 — потерянный во время перезапуска вебхук восстановлен сверкой, поздний повтор не
меняет баланс`), AC-08; `OrderPaymentIT` — AC-09, AC-10, AC-11; `HistoryIT` — AC-12;
`WebhookEndpointIT` — AC-03 (подпись), AC-07 (события не по порядку и повторы).
