-- V900. Демо-данные (профиль demo, docs/PLAN.md T-08).
-- Согласованы с леджером: остаток счёта равен сумме проводок (NFR-03).
-- Роман: $100 доступно, два неоплаченных заказа по $80 (AC-10, AC-11);
-- в истории — пополнение на $100, восстановленное сверкой.
-- Алиса: $250 доступно.
-- Время — UTC (timestamptz).

INSERT INTO customers (id, name, initials)
VALUES ('roman', 'Роман', 'Р'),
       ('alice', 'Алиса', 'А');

-- Доступный баланс: Роман $100 (10000), Алиса $250 (25000).
INSERT INTO accounts (customer_id, balance_minor)
VALUES ('roman', 10000),
       ('alice', 25000);

-- Цикл сверки, которым восстановлено пополнение Романа.
INSERT INTO reconciliation_runs (id, trigger_type, status, started_at, finished_at,
                                 scanned, credited, failed, expired, unknown)
VALUES (501, 'SCHEDULED', 'DONE',
        now() - INTERVAL '4 days',
        now() - INTERVAL '4 days' + INTERVAL '5 seconds',
        1, 1, 0, 0, 0);

-- Пополнения: у Романа — восстановленное сверкой на $100; у Алисы — зачисленное по вебхуку на $250.
INSERT INTO topups (id, customer_id, idempotency_key, amount_minor, method, status, source,
                    failure_reason, operator_operation_id, reconciliation_run_id,
                    created_at, paid_at, credited_at, failed_at)
VALUES (101, 'roman', 'demo-roman-restored-101', 10000, 'CARD', 'CREDITED', 'RECONCILIATION',
        NULL, 'demo-op-101', 501,
        now() - INTERVAL '4 days',
        now() - INTERVAL '4 days' + INTERVAL '30 seconds',
        now() - INTERVAL '4 days' + INTERVAL '2 minutes',
        NULL),
       (102, 'alice', 'demo-alice-topup-102', 25000, 'APPLE_PAY', 'CREDITED', 'WEBHOOK',
        NULL, 'demo-op-102', NULL,
        now() - INTERVAL '5 days',
        now() - INTERVAL '5 days' + INTERVAL '20 seconds',
        now() - INTERVAL '5 days' + INTERVAL '40 seconds',
        NULL);

-- Заказы Романа: два неоплаченных по $80.
INSERT INTO orders (id, customer_id, status, total_minor, items, created_at, paid_at)
VALUES (1048, 'roman', 'NEW', 8000,
        '[{"title":"Беспроводные наушники","amount_minor":4800},{"title":"Чехол для наушников","amount_minor":3200}]'::jsonb,
        now() - INTERVAL '1 day',
        NULL),
       (1049, 'roman', 'NEW', 8000,
        '[{"title":"Механическая клавиатура","amount_minor":8000}]'::jsonb,
        now() - INTERVAL '20 hours',
        NULL);

-- Проводки леджера: +10000 у Романа; +25000 у Алисы.
INSERT INTO ledger_entries (id, customer_id, entry_type, topup_id, payment_id,
                            amount_minor, balance_after_minor, created_at)
VALUES (201, 'roman', 'TOPUP', 101, NULL,
        10000, 10000, now() - INTERVAL '4 days' + INTERVAL '2 minutes'),
       (202, 'alice', 'TOPUP', 102, NULL,
        25000, 25000, now() - INTERVAL '5 days' + INTERVAL '40 seconds');

-- Идентификаторы демо-строк явные: сдвигаем последовательности, чтобы новые записи не конфликтовали.
SELECT setval(pg_get_serial_sequence('reconciliation_runs', 'id'), (SELECT MAX(id) FROM reconciliation_runs));
SELECT setval(pg_get_serial_sequence('topups', 'id'), (SELECT MAX(id) FROM topups));
SELECT setval(pg_get_serial_sequence('orders', 'id'), (SELECT MAX(id) FROM orders));
SELECT setval(pg_get_serial_sequence('ledger_entries', 'id'), (SELECT MAX(id) FROM ledger_entries));
