// Клиент API магазина (docs/architecture.md, §10):
// — базовый путь /api;
// — заголовок X-Customer-Id из состояния покупателя;
// — Idempotency-Key (crypto.randomUUID) для каждого POST;
// — единая обработка ошибок в виде ApiError со стабильным кодом;
// — If-None-Match / ETag для опроса статуса (docs/architecture.md, §11).

import type { Account, Customer } from './types';

const BASE_PATH = '/api';

export class ApiError extends Error {
  /** HTTP-статус; 0 — сеть недоступна. */
  readonly status: number;
  /** Стабильный код ошибки API, например INSUFFICIENT_FUNDS. */
  readonly code: string;
  readonly details: Record<string, unknown> | null;

  constructor(
    status: number,
    code: string,
    message: string,
    details: Record<string, unknown> | null = null,
  ) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export type RequestOptions = {
  method?: HttpMethod;
  body?: unknown;
  /**
   * Ключ идемпотентности для POST. По умолчанию генерируется новый crypto.randomUUID();
   * чтобы повтор запроса был безопасным, передайте тот же ключ явно.
   */
  idempotencyKey?: string;
  /** Значение If-None-Match для опроса с ETag: ответ 304 без тела. */
  ifNoneMatch?: string | null;
  signal?: AbortSignal;
};

export type ApiResult<T> = {
  status: number;
  /** Тело ответа; null — при ответе 304 (If-None-Match) или пустом теле. */
  data: T | null;
  etag: string | null;
};

function randomUUID(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  // Незащищённый контекст (не localhost): crypto.randomUUID недоступен.
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

export class ApiClient {
  private readonly getCustomerId: () => string | null;

  constructor(getCustomerId: () => string | null) {
    this.getCustomerId = getCustomerId;
  }

  async request<T>(path: string, options: RequestOptions = {}): Promise<ApiResult<T>> {
    const method = options.method ?? 'GET';
    const headers = new Headers();
    headers.set('Accept', 'application/json');
    const customerId = this.getCustomerId();
    if (customerId !== null) {
      headers.set('X-Customer-Id', customerId);
    }
    if (options.body !== undefined) {
      headers.set('Content-Type', 'application/json');
    }
    if (method === 'POST') {
      headers.set('Idempotency-Key', options.idempotencyKey ?? randomUUID());
    }
    if (options.ifNoneMatch) {
      headers.set('If-None-Match', options.ifNoneMatch);
    }

    let response: Response;
    try {
      response = await fetch(`${BASE_PATH}${path}`, {
        method,
        headers,
        body: options.body === undefined ? undefined : JSON.stringify(options.body),
        signal: options.signal,
      });
    } catch {
      throw new ApiError(0, 'NETWORK', 'Сервис недоступен. Попробуйте ещё раз позже.');
    }

    const etag = response.headers.get('ETag');
    if (response.status === 304) {
      return { status: 304, data: null, etag };
    }
    if (!response.ok) {
      throw await toApiError(response);
    }
    return { status: response.status, data: await toBody<T>(response), etag };
  }

  /** Список демо-покупателей для переключателя в шапке. */
  async getCustomers(): Promise<Customer[]> {
    const result = await this.request<Customer[]>('/customers');
    return result.data as Customer[];
  }

  /** Баланс текущего покупателя. */
  async getAccount(): Promise<Account> {
    const result = await this.request<Account>('/account');
    return result.data as Account;
  }
}

async function toBody<T>(response: Response): Promise<T | null> {
  const text = await response.text();
  if (!text) {
    return null;
  }
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new ApiError(response.status, 'BAD_RESPONSE', 'Сервис вернул ответ в неожиданном формате.');
  }
}

async function toApiError(response: Response): Promise<ApiError> {
  const text = await response.text();
  let body: unknown = null;
  if (text) {
    try {
      body = JSON.parse(text);
    } catch {
      body = null;
    }
  }
  if (isRecord(body) && typeof body.code === 'string' && typeof body.message === 'string') {
    const details = isRecord(body.details) ? body.details : null;
    return new ApiError(response.status, body.code, body.message, details);
  }
  return new ApiError(
    response.status,
    'UNEXPECTED_RESPONSE',
    `Запрос не выполнен (HTTP ${response.status}).`,
  );
}
