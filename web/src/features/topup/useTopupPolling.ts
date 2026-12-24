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
  /** Защитный таймаут ожидания ручной проверки; по умолчанию 30 секунд. */
  checkTimeoutMs?: number;
};

export type TopupPollingResult = {
  topup: Topup | null;
  status: LoadStatus;
  error: ApiError | null;
  /** Идёт ожидание результата «Проверить сейчас»: один POST и ожидание терминального статуса. */
  checking: boolean;
  /** Таймаут ожидания истёк: показываем «Оператор ещё не подтвердил — проверим автоматически». */
  checkTimedOut: boolean;
  /** «Проверить сейчас»: один POST /api/topups/{id}/refresh и ожидание результата сверки. */
  refresh: () => Promise<void>;
};

const DEFAULT_POLL_INTERVAL_MS = 1000;
const DEFAULT_CHECK_TIMEOUT_MS = 30_000;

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
  const checkTimeoutMs = options.checkTimeoutMs ?? DEFAULT_CHECK_TIMEOUT_MS;
  const { api, customer, customersStatus } = useCustomer();
  const customerId = customer?.id ?? null;

  const [topup, setTopup] = useState<Topup | null>(null);
  const [status, setStatus] = useState<LoadStatus>('loading');
  const [error, setError] = useState<ApiError | null>(null);
  const [checkError, setCheckError] = useState<ApiError | null>(null);
  const [checking, setChecking] = useState(false);
  const [checkTimedOut, setCheckTimedOut] = useState(false);
  const stopPollingRef = useRef<(() => void) | null>(null);
  const checkActiveRef = useRef(false);
  const checkTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const clearCheckTimeout = useCallback(() => {
    if (checkTimeoutRef.current !== null) {
      clearTimeout(checkTimeoutRef.current);
      checkTimeoutRef.current = null;
    }
  }, []);

  // Терминальный статус (из ручного refresh, опроса или вебхука) снимает ожидание.
  useEffect(() => {
    if (topup !== null && isTerminalTopup(topup)) {
      checkActiveRef.current = false;
      clearCheckTimeout();
      setChecking(false);
      setCheckTimedOut(false);
      setCheckError(null);
    }
  }, [topup, clearCheckTimeout]);

  useEffect(
    () => () => {
      checkActiveRef.current = false;
      clearCheckTimeout();
    },
    [clearCheckTimeout],
  );

  useEffect(() => {
    checkActiveRef.current = false;
    clearCheckTimeout();
    setChecking(false);
    setCheckTimedOut(false);
    setCheckError(null);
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
  }, [api, customerId, customersStatus, topupId, pollIntervalMs, clearCheckTimeout]);

  const refresh = useCallback(async () => {
    if (topupId === null || checkActiveRef.current) {
      return; // один POST на проверку; повторные клики и POST раз в секунду не нужны
    }
    checkActiveRef.current = true;
    setChecking(true);
    setCheckTimedOut(false);
    setCheckError(null);
    clearCheckTimeout();
    checkTimeoutRef.current = setTimeout(() => {
      checkTimeoutRef.current = null;
      checkActiveRef.current = false;
      setChecking(false);
      setCheckTimedOut(true);
    }, checkTimeoutMs);
    try {
      const next = await api.refreshTopup(topupId);
      setTopup(next);
      setError(null);
      setCheckError(null);
      setStatus('ready');
      if (isTerminalTopup(next)) {
        // Ручная проверка уже получила конечный статус — ждать и опрашивать больше нечего.
        stopPollingRef.current?.();
        checkActiveRef.current = false;
        clearCheckTimeout();
        setChecking(false);
        setCheckTimedOut(false);
      }
      // PROCESSING: спиннер остаётся, дальше работает существующий опрос раз в секунду.
    } catch (caught) {
      // Ошибку ручной проверки держим отдельно: фоновый опрос не должен стирать её
      // через секунду, пока пользователь не увидит сообщение.
      setCheckError(toApiError(caught));
      checkActiveRef.current = false;
      clearCheckTimeout();
      setChecking(false);
      setCheckTimedOut(false);
    }
  }, [api, topupId, checkTimeoutMs, clearCheckTimeout]);

  return { topup, status, error: checkError ?? error, checking, checkTimedOut, refresh };
}
