// Опрос статуса пополнения для «билета» (docs/architecture.md, §11; AC-02).
// GET /api/topups/{id} раз в секунду с джиттером ±100 мс, с If-None-Match/ETag;
// ответ 304 сохраняет предыдущее состояние, опрос прекращается в CREDITED и FAILED.

import { useCallback, useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import type { Topup } from '../../api/types';
import { useCustomer } from '../../state/customer-context';
import type { LoadStatus } from '../../state/customer-context';

export type TopupPollingOptions = {
  /** Интервал опроса в миллисекундах; по умолчанию 1000. Для тестов можно уменьшить. */
  pollIntervalMs?: number;
};

export type TopupPollingResult = {
  topup: Topup | null;
  status: LoadStatus;
  error: ApiError | null;
  refreshing: boolean;
  /** «Проверить сейчас»: POST /api/topups/{id}/refresh и сразу обновить состояние. */
  refresh: () => Promise<void>;
};

const DEFAULT_POLL_INTERVAL_MS = 1000;

export function isTerminalTopup(topup: Topup): boolean {
  return topup.status === 'CREDITED' || topup.status === 'FAILED';
}

function toApiError(caught: unknown): ApiError {
  if (caught instanceof ApiError) {
    return caught;
  }
  return new ApiError(0, 'UNKNOWN', 'Не удалось обновить статус платежа.');
}

export function useTopupPolling(
  topupId: string | null,
  options: TopupPollingOptions = {},
): TopupPollingResult {
  const pollIntervalMs = options.pollIntervalMs ?? DEFAULT_POLL_INTERVAL_MS;
  const { api, customer, customersStatus } = useCustomer();
  const customerId = customer?.id ?? null;

  const [topup, setTopup] = useState<Topup | null>(null);
  const [status, setStatus] = useState<LoadStatus>('loading');
  const [error, setError] = useState<ApiError | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const stopPollingRef = useRef<(() => void) | null>(null);

  useEffect(() => {
    if (topupId === null) {
      setTopup(null);
      setStatus('error');
      setError(new ApiError(404, 'NOT_FOUND', 'Пополнение не найдено.'));
      return;
    }
    if (customerId === null) {
      setTopup(null);
      if (customersStatus === 'error') {
        setStatus('error');
        setError(new ApiError(0, 'CUSTOMERS_UNAVAILABLE', 'Не удалось загрузить покупателя.'));
      } else if (customersStatus === 'ready') {
        setStatus('error');
        setError(new ApiError(0, 'CUSTOMER_REQUIRED', 'Покупатель не выбран.'));
      } else {
        setStatus('loading');
        setError(null);
      }
      return;
    }

    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let stopped = false;
    let etag: string | null = null;

    const stop = () => {
      stopped = true;
      cancelled = true;
      if (timer !== null) {
        clearTimeout(timer);
        timer = null;
      }
    };
    stopPollingRef.current = stop;

    setTopup(null);
    setStatus('loading');
    setError(null);

    const scheduleNext = () => {
      if (cancelled || stopped) {
        return;
      }
      // Джиттер ±100 мс при секунде; при маленьком тестовом интервале — ±10%,
      // чтобы тесты не ждали лишнюю секунду.
      const jitter = Math.min(100, pollIntervalMs * 0.1);
      const delay = pollIntervalMs + (Math.random() * 2 - 1) * jitter;
      timer = setTimeout(() => {
        void poll();
      }, Math.max(0, delay));
    };

    const poll = async () => {
      try {
        const result = await api.getTopup(topupId, etag);
        if (cancelled) {
          return;
        }
        if (result.status === 304) {
          // Состояние не изменилось: оставляем предыдущее пополнение.
          setError(null);
          setStatus('ready');
          scheduleNext();
          return;
        }
        if (result.data === null) {
          setError(new ApiError(0, 'BAD_RESPONSE', 'Сервис вернул пустой ответ.'));
          setStatus('error');
          scheduleNext();
          return;
        }
        const next = result.data;
        if (result.etag !== null) {
          etag = result.etag;
        }
        setTopup(next);
        setError(null);
        setStatus('ready');
        if (isTerminalTopup(next)) {
          stopped = true;
          return;
        }
        scheduleNext();
      } catch (caught) {
        if (cancelled) {
          return;
        }
        const apiError = toApiError(caught);
        setError(apiError);
        setStatus('error');
        if (apiError.status === 404) {
          return;
        }
        scheduleNext();
      }
    };

    void poll();

    return () => {
      stop();
      if (stopPollingRef.current === stop) {
        stopPollingRef.current = null;
      }
    };
  }, [api, customerId, customersStatus, topupId, pollIntervalMs]);

  const refresh = useCallback(async () => {
    if (topupId === null) {
      return;
    }
    setRefreshing(true);
    try {
      const next = await api.refreshTopup(topupId);
      setTopup(next);
      setError(null);
      setStatus('ready');
      if (isTerminalTopup(next)) {
        // Ручная проверка уже получила конечный статус — следующий GET не нужен.
        stopPollingRef.current?.();
      }
    } catch (caught) {
      setError(toApiError(caught));
    } finally {
      setRefreshing(false);
    }
  }, [api, topupId]);

  return { topup, status, error, refreshing, refresh };
}
