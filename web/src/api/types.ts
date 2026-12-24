// Контракт API магазина — docs/architecture.md, §10.
// Деньги — минорные единицы (суффикс `_minor`), время — ISO-8601 UTC.

/** Демо-покупатель для переключателя в шапке. */
export type Customer = {
  id: string;
  name: string;
  initials: string;
};

/** Ответ GET /api/account: покупатель, доступный баланс и сумма в обработке. */
export type Account = {
  customer: Customer;
  available_minor: number;
  pending_minor: number;
};

/** Товар каталога — GET /api/products (витрина магазина). */
export type Product = {
  id: string;
  slug: string;
  title: string;
  description: string;
  category: string;
  price_minor: number;
};

/** Способ оплаты пополнения. */
export type PaymentMethod = 'APPLE_PAY' | 'GOOGLE_PAY' | 'CARD';

export type TopupStatus = 'PROCESSING' | 'CREDITED' | 'FAILED';

/** Источник зачисления: вебхук оператора или сверка (docs/architecture.md, §4). */
export type TopupSource = 'WEBHOOK' | 'RECONCILIATION';

export type TopupFailureReason = 'DECLINED' | 'EXPIRED' | 'NOT_FOUND';

/** Пополнение — GET /api/topups/{id}, POST /api/topups (docs/architecture.md, §10). */
export type Topup = {
  id: string;
  customer_id: string;
  amount_minor: number;
  method: PaymentMethod;
  status: TopupStatus;
  source: TopupSource | null;
  failure_reason: TopupFailureReason | null;
  reconciliation_run_id: string | null;
  created_at: string;
  paid_at: string | null;
  credited_at: string | null;
  failed_at: string | null;
};

export type OrderStatus = 'NEW' | 'PAID';

/** Позиция состава заказа (в базе — JSONB). */
export type OrderItem = {
  title: string;
  amount_minor: number;
};

/** Заказ — GET /api/orders/{id} (docs/architecture.md, §10). */
export type Order = {
  id: string;
  customer_id: string;
  status: OrderStatus;
  items: OrderItem[];
  total_minor: number;
  created_at: string;
  paid_at: string | null;
};

export type HistoryType = 'TOPUP' | 'ORDER_PAYMENT';

/**
 * Операция истории: тип, время, способ, статус, сумма и остаток после операции.
 * Статусы — те же, что у пополнений и оплат заказов (восстановленные помечены `restored`).
 */
export type HistoryItem = {
  id: string;
  type: HistoryType;
  title: string;
  method: string | null;
  status: TopupStatus | 'SUCCEEDED' | 'DECLINED';
  amount_minor: number;
  balance_after_minor: number | null;
  restored: boolean;
  restored_at: string | null;
  reconciliation_run_id: string | null;
  topup_id: string | null;
  order_id: string | null;
  occurred_at: string;
};

/** Ответ GET /api/history: три цифры сверху и страница операций. */
export type HistoryPage = {
  available_minor: number;
  pending_minor: number;
  /** Восстановлено сверкой за 30 дней: количество и сумма. */
  restored_30d: { count: number; amount_minor: number };
  items: HistoryItem[];
  /** Курсор следующей страницы, если операций больше. */
  next_cursor: string | null;
};

export type ReconciliationTrigger = 'SCHEDULED' | 'MANUAL';
export type ReconciliationRunStatus = 'RUNNING' | 'DONE' | 'ERROR';

/** Запуск сверки — GET /api/reconciliation/runs (docs/architecture.md, §8). */
export type ReconciliationRun = {
  id: string;
  trigger: ReconciliationTrigger;
  status: ReconciliationRunStatus;
  started_at: string;
  finished_at: string | null;
  scanned: number;
  credited: number;
  failed: number;
  expired: number;
  unknown: number;
  error: string | null;
};

/** Восстановленная сверкой операция — GET /api/reconciliation/restored. */
export type RestoredItem = {
  topup_id: string;
  amount_minor: number;
  reconciliation_run_id: string;
  credited_at: string;
};

/** Детали ошибки, например `missing_minor` при INSUFFICIENT_FUNDS. */
export type ErrorDetails = Record<string, unknown>;

/** Единая форма ошибки API (docs/architecture.md, §10). */
export type ApiErrorBody = {
  code: string;
  message: string;
  details?: ErrorDetails | null;
};
