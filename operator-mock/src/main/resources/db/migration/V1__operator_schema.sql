-- Схема базы operator (architecture.md, §5): платежи оператора и доставки вебхуков.
-- Деньги — BIGINT в минорных единицах, время — timestamptz (AGENTS.md «Деньги и время»).

CREATE TABLE payments (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    -- Ссылка магазина (id пополнения): повтор регистрации возвращает ту же операцию.
    merchant_reference TEXT        NOT NULL UNIQUE,
    -- Монотонный номер для курсора списка операций.
    seq                BIGSERIAL   NOT NULL UNIQUE,
    amount_minor       BIGINT      NOT NULL CHECK (amount_minor > 0),
    method             TEXT        NOT NULL,
    status             TEXT        NOT NULL DEFAULT 'PENDING'
                       CHECK (status IN ('PENDING', 'AUTHORIZED', 'SUCCESS', 'FAILED')),
    -- Сканер доводит AUTHORIZED до конечного состояния, когда время вышло.
    confirm_due_at     TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    authorized_at      TIMESTAMPTZ,
    completed_at       TIMESTAMPTZ,
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Сканер жизненного цикла: платежи, время подтверждения которых вышло.
CREATE INDEX payments_due_idx ON payments (confirm_due_at) WHERE status = 'AUTHORIZED';

-- Список операций: порядок (updated_at, seq), странично курсором.
CREATE INDEX payments_updated_idx ON payments (updated_at, seq);

CREATE TABLE deliveries (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id        UUID        NOT NULL UNIQUE,
    operation_id    UUID        NOT NULL REFERENCES payments (id),
    reference       TEXT        NOT NULL,
    event_type      TEXT        NOT NULL,
    -- Готовое JSON-тело вебхука: подпись считается по нему в момент отправки.
    payload         TEXT        NOT NULL,
    attempts        INT         NOT NULL DEFAULT 0,
    status          TEXT        NOT NULL DEFAULT 'QUEUED'
                    CHECK (status IN ('QUEUED', 'DELIVERED', 'EXHAUSTED')),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Очередь диспетчера: поставленные в очередь доставки, время которых вышло.
CREATE INDEX deliveries_due_idx ON deliveries (next_attempt_at) WHERE status = 'QUEUED';
