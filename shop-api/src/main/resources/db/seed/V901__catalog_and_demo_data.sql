-- V901. Расширенные демо-данные и каталог товаров (профиль demo, T-08 + витрина).
-- V900 остаётся базой (Роман $100 и два неоплаченных заказа по $80, Алиса $250,
-- восстановленное сверкой пополнение Романа); этот файл добавляет товары каталога,
-- третьего покупателя и больше операций. Леджер согласован: остаток счёта равен
-- сумме проводок у каждого покупателя (NFR-03). Время — UTC (timestamptz).

-- Каталог: реальные товары, из которых собраны заказы покупателей.
INSERT INTO products (id, slug, title, description, category, price_minor)
VALUES (1, 'wireless-headphones', 'Беспроводные наушники',
        'Наложные наушники с активным шумоподавлением и до 30 часов работы от одного заряда.',
        'Аудио', 4800),
       (2, 'headphone-case', 'Чехол для наушников',
        'Жёсткий чехол с отделением для кабеля и креплением к рюкзаку.',
        'Аксессуары', 3200),
       (3, 'mechanical-keyboard', 'Механическая клавиатура',
        'Компактная клавиатура 75% с hot-swap переключателями и подсветкой.',
        'Периферия', 8000),
       (4, 'wireless-mouse', 'Беспроводная мышь',
        'Эргономичная мышь с бесшумными кнопками и зарядкой через USB-C.',
        'Периферия', 4500),
       (5, 'usb-c-hub', 'USB-C хаб 7-в-1',
        'HDMI, два USB-A, USB-C с зарядкой, кардридер и Ethernet в одном корпусе.',
        'Аксессуары', 5900),
       (6, 'desk-lamp', 'Настольная лампа',
        'LED-лампа с тёплым и холодным светом и плавной регулировкой яркости.',
        'Дом', 5200),
       (7, 'thermocup', 'Термокружка',
        'Стальная кружка объёмом 450 мл, держит тепло до 6 часов.',
        'Дом', 2800),
       (8, 'laptop-backpack', 'Рюкзак для ноутбука',
        'Городской рюкзак на 16 дюймов с влагозащитой и отделением для аксессуаров.',
        'Аксессуары', 6500),
       (9, 'webcam-full-hd', 'Веб-камера Full HD',
        'Разрешение 1080p, автофокус и встроенный микрофон с шумоподавлением.',
        'Периферия', 6900),
       (10, 'desk-mat', 'Коврик для стола',
        'Большой тканевый коврик 80×40 см с прошитым краем и нескользящей основой.',
        'Аксессуары', 1900);

-- Третий демо-покупатель: Мария.
INSERT INTO customers (id, name, initials)
VALUES ('maria', 'Мария', 'М');

INSERT INTO accounts (customer_id, balance_minor)
VALUES ('maria', 7500);

-- Дополнительные пополнения:
-- 103 — Алиса, зачислено по вебхуку; 104 — Мария, зачислено по вебхуку;
-- 105 — Мария, ещё в обработке; 106 — Алиса, отказ оператора.
INSERT INTO topups (id, customer_id, idempotency_key, amount_minor, method, status, source,
                    failure_reason, operator_operation_id, reconciliation_run_id,
                    created_at, paid_at, credited_at, failed_at)
VALUES (103, 'alice', 'demo-alice-topup-103', 8000, 'CARD', 'CREDITED', 'WEBHOOK',
        NULL, 'demo-op-103', NULL,
        now() - INTERVAL '3 days',
        now() - INTERVAL '3 days' + INTERVAL '20 seconds',
        now() - INTERVAL '3 days' + INTERVAL '40 seconds',
        NULL),
       (104, 'maria', 'demo-maria-topup-104', 12000, 'APPLE_PAY', 'CREDITED', 'WEBHOOK',
        NULL, 'demo-op-104', NULL,
        now() - INTERVAL '2 days',
        now() - INTERVAL '2 days' + INTERVAL '25 seconds',
        now() - INTERVAL '2 days' + INTERVAL '55 seconds',
        NULL),
       (105, 'maria', 'demo-maria-topup-105', 3000, 'GOOGLE_PAY', 'PROCESSING', NULL,
        NULL, 'demo-op-105', NULL,
        now() - INTERVAL '2 hours',
        now() - INTERVAL '110 minutes',
        NULL,
        NULL),
       (106, 'alice', 'demo-alice-topup-106', 2000, 'APPLE_PAY', 'FAILED', NULL,
        'DECLINED', 'demo-op-106', NULL,
        now() - INTERVAL '6 days',
        now() - INTERVAL '6 days' + INTERVAL '15 seconds',
        NULL,
        now() - INTERVAL '6 days' + INTERVAL '5 minutes');

-- Дополнительные заказы: оплаченные и неоплаченные (суммы совпадают с товарами каталога).
INSERT INTO orders (id, customer_id, status, total_minor, items, created_at, paid_at)
VALUES (1050, 'alice', 'PAID', 8000,
        '[{"title":"Беспроводные наушники","amount_minor":4800},{"title":"Чехол для наушников","amount_minor":3200}]'::jsonb,
        now() - INTERVAL '2 days',
        now() - INTERVAL '2 days' + INTERVAL '3 minutes'),
       (1051, 'alice', 'NEW', 8400,
        '[{"title":"Рюкзак для ноутбука","amount_minor":6500},{"title":"Коврик для стола","amount_minor":1900}]'::jsonb,
        now() - INTERVAL '1 day',
        NULL),
       (1052, 'alice', 'NEW', 12800,
        '[{"title":"Веб-камера Full HD","amount_minor":6900},{"title":"USB-C хаб 7-в-1","amount_minor":5900}]'::jsonb,
        now() - INTERVAL '5 hours',
        NULL),
       (1053, 'maria', 'PAID', 4500,
        '[{"title":"Беспроводная мышь","amount_minor":4500}]'::jsonb,
        now() - INTERVAL '1 day',
        now() - INTERVAL '1 day' + INTERVAL '2 minutes'),
       (1054, 'maria', 'NEW', 5200,
        '[{"title":"Настольная лампа","amount_minor":5200}]'::jsonb,
        now() - INTERVAL '3 hours',
        NULL),
       (1055, 'maria', 'NEW', 1900,
        '[{"title":"Коврик для стола","amount_minor":1900}]'::jsonb,
        now() - INTERVAL '1 hour',
        NULL);

-- Успешные оплаты заказов 1050 (Алиса) и 1053 (Мария).
INSERT INTO payments (id, order_id, customer_id, idempotency_key, amount_minor, status, created_at)
VALUES (301, 1050, 'alice', 'demo-alice-paid-1050', 8000, 'SUCCEEDED',
        now() - INTERVAL '2 days' + INTERVAL '3 minutes'),
       (302, 1053, 'maria', 'demo-maria-paid-1053', 4500, 'SUCCEEDED',
        now() - INTERVAL '1 day' + INTERVAL '2 minutes');

-- Проводки леджера: Алиса +25000 (V900), +8000, −8000; Мария +12000, −4500.
INSERT INTO ledger_entries (id, customer_id, entry_type, topup_id, payment_id,
                            amount_minor, balance_after_minor, created_at)
VALUES (203, 'alice', 'TOPUP', 103, NULL,
        8000, 33000, now() - INTERVAL '3 days' + INTERVAL '40 seconds'),
       (204, 'alice', 'ORDER_PAYMENT', NULL, 301,
        -8000, 25000, now() - INTERVAL '2 days' + INTERVAL '3 minutes'),
       (205, 'maria', 'TOPUP', 104, NULL,
        12000, 12000, now() - INTERVAL '2 days' + INTERVAL '55 seconds'),
       (206, 'maria', 'ORDER_PAYMENT', NULL, 302,
        -4500, 7500, now() - INTERVAL '1 day' + INTERVAL '2 minutes');

-- Обработанные вебхуки для зачисленных по вебхуку пополнений (для полноты inbox).
INSERT INTO webhook_events (id, operator_event_id, event_type, operation_id, reference, body,
                            status, attempts, result, next_attempt_at, received_at, processed_at)
VALUES (1, 'demo-event-102', 'payment.confirmed', 'demo-op-102', '102', '{}',
        'QUEUED', 0, 'OK', now() - INTERVAL '5 days' + INTERVAL '40 seconds',
        now() - INTERVAL '5 days' + INTERVAL '40 seconds',
        now() - INTERVAL '5 days' + INTERVAL '41 seconds'),
       (2, 'demo-event-103', 'payment.confirmed', 'demo-op-103', '103', '{}',
        'QUEUED', 0, 'OK', now() - INTERVAL '3 days' + INTERVAL '40 seconds',
        now() - INTERVAL '3 days' + INTERVAL '40 seconds',
        now() - INTERVAL '3 days' + INTERVAL '41 seconds'),
       (3, 'demo-event-104', 'payment.confirmed', 'demo-op-104', '104', '{}',
        'QUEUED', 0, 'OK', now() - INTERVAL '2 days' + INTERVAL '55 seconds',
        now() - INTERVAL '2 days' + INTERVAL '55 seconds',
        now() - INTERVAL '2 days' + INTERVAL '56 seconds');

-- Идентификаторы демо-строк явные: сдвигаем последовательности, чтобы новые записи не конфликтовали.
SELECT setval(pg_get_serial_sequence('products', 'id'), (SELECT MAX(id) FROM products));
SELECT setval(pg_get_serial_sequence('topups', 'id'), (SELECT MAX(id) FROM topups));
SELECT setval(pg_get_serial_sequence('orders', 'id'), (SELECT MAX(id) FROM orders));
SELECT setval(pg_get_serial_sequence('payments', 'id'), (SELECT MAX(id) FROM payments));
SELECT setval(pg_get_serial_sequence('ledger_entries', 'id'), (SELECT MAX(id) FROM ledger_entries));
SELECT setval(pg_get_serial_sequence('webhook_events', 'id'), (SELECT MAX(id) FROM webhook_events));
