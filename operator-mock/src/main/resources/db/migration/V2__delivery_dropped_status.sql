-- Режим сбоя webhook_drop (T-06): потерянное событие хранится отдельной строкой
-- со статусом DROPPED, чтобы его было видно в очереди; повтор делается
-- администратором (redeliver) с новым event_id. Повтора у DROPPED нет:
-- диспетчер забирает только QUEUED.
-- Миграция только вперёд, существующие строки не меняются.

ALTER TABLE deliveries
    DROP CONSTRAINT deliveries_status_check;

ALTER TABLE deliveries
    ADD CONSTRAINT deliveries_status_check
    CHECK (status IN ('QUEUED', 'DELIVERED', 'EXHAUSTED', 'DROPPED'));
