// Клиент API магазина (docs/architecture.md, §10):
// — базовый путь /api;
// — заголовок X-Customer-Id из состояния покупателя;
// — Idempotency-Key (crypto.randomUUID) для каждого POST;
// — единая обработка ошибок в виде ApiError со стабильным кодом;
// — If-None-Match / ETag для опроса статуса (docs/architecture.md, §11).

import type {
  Account,
  Customer,
  HistoryPage,
  HistoryType,
  Order,
  PaymentMethod,
  Product,
  Topup,
} from './types';

const BASE_PATH = '/api';

export type HistoryQuery = {
  type?: HistoryType;
  from?: string;
  to?: string;
  limit?: number;
  cursor?: string | null;
};

function toQueryString(query: Record<string, string | number | null | undefined>): string {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== '') {
      params.set(key, String(value));
    }
  }
  const text = params.toString();
  return text ? `?${text}` : '';
}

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

  /** Товары каталога витрины. */
  async getProducts(): Promise<Product[]> {
    const result = await this.request<Product[]>('/products');
    return result.data as Product[];
  }

  /** Пополнение по идентификатору; при ifNoneMatch сервер может ответить 304 без тела. */
  async getTopup(id: string, ifNoneMatch: string | null = null): Promise<ApiResult<Topup>> {
    return this.request<Topup>(`/topups/${encodeURIComponent(id)}`, { ifNoneMatch });
  }

  /** Создание пополнения; повтор с тем же ключом возвращает существующее пополнение. */
  async createTopup(
    input: { amount_minor: number; method: PaymentMethod },
    idempotencyKey: string,
  ): Promise<Topup> {
    const result = await this.request<Topup>('/topups', {
      method: 'POST',
      body: input,
      idempotencyKey,
    });
    return result.data as Topup;
  }

  /** Шаг «Оплата»: подтверждение кошелька у оператора, возвращает пополнение с paid_at. */
  async confirmTopup(id: string): Promise<Topup> {
    const result = await this.request<Topup>(`/topups/${encodeURIComponent(id)}/confirm`, {
      method: 'POST',
    });
    return result.data as Topup;
  }

  /** «Проверить сейчас»: ручная сверка одного пополнения (не чаще раза в 2 секунды). */
  async refreshTopup(id: string): Promise<Topup> {
    const result = await this.request<Topup>(`/topups/${encodeURIComponent(id)}/refresh`, {
      method: 'POST',
    });
    return result.data as Topup;
  }

  /** История операций с фильтрами и курсором следующей страницы. */
  async getHistory(query: HistoryQuery = {}): Promise<HistoryPage> {
    const search = toQueryString({
      type: query.type,
      from: query.from,
      to: query.to,
      limit: query.limit,
      cursor: query.cursor,
    });
    const result = await this.request<HistoryPage>(`/history${search}`);
    return result.data as HistoryPage;
  }

  /** Заказы текущего покупателя. */
  async getOrders(): Promise<Order[]> {
    const result = await this.request<Order[]>('/orders');
    return result.data as Order[];
  }

  /** Заказ по идентификатору. */
  async getOrder(id: string): Promise<Order> {
    const result = await this.request<Order>(`/orders/${encodeURIComponent(id)}`);
    return result.data as Order;
  }

  /** Оформить неоплаченный заказ из товара каталога. */
  async createOrder(productId: string): Promise<Order> {
    const result = await this.request<Order>('/orders', {
      method: 'POST',
      body: { product_id: productId },
    });
    return result.data as Order;
  }

  /** Оплата заказа с внутреннего баланса; повтор с тем же ключом не списывает второй раз. */
  async payOrder(id: string, idempotencyKey: string): Promise<Order> {
    const result = await this.request<Order>(`/orders/${encodeURIComponent(id)}/payment`, {
      method: 'POST',
      idempotencyKey,
    });
    return result.data as Order;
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
