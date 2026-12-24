// История операций (SPEC §5, AC-08, AC-12): три цифры сверху, фильтры типа и периода,
// карточки операций с остатком «Баланс после» (в том числе на телефоне), пометка восстановленных.

import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import type { HistoryItem, HistoryPage as HistoryPageData } from '../../api/types';
import { Icon } from '../../layout/icons';
import { formatEventTime, paymentMethodLabel } from '../../lib/display';
import { formatMoney, formatSignedMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';
import type { LoadStatus } from '../../state/customer-context';

type FilterValue = 'ALL' | 'TOPUP' | 'ORDER_PAYMENT' | 'RESTORED';
type PeriodValue = '30' | '90' | 'all';

const FILTERS: Array<{ value: FilterValue; label: string }> = [
  { value: 'ALL', label: 'Все' },
  { value: 'TOPUP', label: 'Пополнения' },
  { value: 'ORDER_PAYMENT', label: 'Заказы' },
  { value: 'RESTORED', label: 'Восстановленные' },
];

const DAY_MS = 86_400_000;

function periodToFrom(period: PeriodValue): string | undefined {
  if (period === 'all') {
    return undefined;
  }
  const days = period === '30' ? 30 : 90;
  return new Date(Date.now() - days * DAY_MS).toISOString();
}

function apiType(filter: FilterValue): 'TOPUP' | 'ORDER_PAYMENT' | undefined {
  if (filter === 'TOPUP' || filter === 'ORDER_PAYMENT') {
    return filter;
  }
  return undefined;
}

function toApiError(caught: unknown): ApiError {
  return caught instanceof ApiError
    ? caught
    : new ApiError(0, 'UNKNOWN', 'Не удалось загрузить историю.');
}

function statusInfo(item: HistoryItem): { className: string; label: string } {
  if (item.restored) {
    return { className: 'pill rec', label: 'Восстановлено сверкой' };
  }
  switch (item.status) {
    case 'PROCESSING':
      return { className: 'pill wait', label: 'В обработке' };
    case 'CREDITED':
      return { className: 'pill ok', label: 'Зачислено' };
    case 'FAILED':
      return { className: 'pill bad', label: 'Не прошло' };
    case 'SUCCEEDED':
      return { className: 'pill ok', label: 'Оплачен' };
    case 'DECLINED':
      return { className: 'pill bad', label: 'Недостаточно средств' };
    default:
      return { className: 'pill', label: item.status };
  }
}

function restoredExplanation(item: HistoryItem): string {
  const parts: string[] = [];
  parts.push('Вебхук оператора не получен или задержался — операция восстановлена сверкой.');
  if (item.restored_at !== null) {
    parts.push(` Когда: ${formatEventTime(item.restored_at)}`);
  }
  if (item.reconciliation_run_id !== null) {
    parts.push(`, цикл сверки №${item.reconciliation_run_id}`);
  }
  parts.push('. Сумма уже в балансе, повторное зачисление исключено.');
  return parts.join('');
}

function cardClass(item: HistoryItem): string {
  if (item.restored) {
    return 'ev rec';
  }
  if (item.status === 'FAILED' || item.status === 'DECLINED') {
    return 'ev bad';
  }
  if (item.type === 'TOPUP') {
    return 'ev in';
  }
  return 'ev';
}

function HistoryCard({ item }: { item: HistoryItem }) {
  const status = statusInfo(item);
  const method = paymentMethodLabel(item.method);
  const subtitle = method === null
    ? formatEventTime(item.occurred_at)
    : `${formatEventTime(item.occurred_at)} · ${method}`;
  const amountMinor =
    item.type === 'ORDER_PAYMENT'
      ? -Math.abs(item.amount_minor)
      : Math.abs(item.amount_minor);
  const amountText =
    item.type === 'TOPUP' && item.status === 'FAILED'
      ? formatMoney(Math.abs(item.amount_minor))
      : formatSignedMoney(amountMinor);
  const amountClass =
    item.type === 'TOPUP' && item.status !== 'FAILED' ? 'pos num' : 'num';

  return (
    <article className={cardClass(item)}>
      <Icon name={item.restored || item.type === 'TOPUP' ? 'in' : 'bag'} />
      <div className="evc">
        <div className="l1">
          <b>{item.title}</b>
          <span className={status.className}>
            <i className="dot" aria-hidden="true" />
            {status.label}
          </span>
        </div>
        <span>{subtitle}</span>
      </div>
      <b className={amountClass}>{amountText}</b>
      <div className="ba">
        <span>Баланс после</span>
        <b className="num">
          {item.balance_after_minor === null ? '—' : formatMoney(item.balance_after_minor)}
        </b>
      </div>
      {item.restored && <span className="why">{restoredExplanation(item)}</span>}
    </article>
  );
}

export function HistoryPage() {
  const { api, customer, customersStatus } = useCustomer();
  const customerId = customer?.id ?? null;

  const [filter, setFilter] = useState<FilterValue>('ALL');
  const [period, setPeriod] = useState<PeriodValue>('30');
  const [summary, setSummary] = useState<Pick<
    HistoryPageData,
    'available_minor' | 'pending_minor' | 'restored_30d'
  > | null>(null);
  const [items, setItems] = useState<HistoryItem[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [status, setStatus] = useState<LoadStatus>('loading');
  const [error, setError] = useState<ApiError | null>(null);
  const [loadingMore, setLoadingMore] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const generationRef = useRef(0);

  useEffect(() => {
    if (customerId === null) {
      setItems([]);
      setSummary(null);
      setNextCursor(null);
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
    ++generationRef.current;
    setStatus('loading');
    setLoadingMore(false);
    setError(null);
    setItems([]);
    setSummary(null);
    setNextCursor(null);

    api
      .getHistory({
        type: apiType(filter),
        from: periodToFrom(period),
      })
      .then((page) => {
        if (cancelled) {
          return;
        }
        setSummary({
          available_minor: page.available_minor,
          pending_minor: page.pending_minor,
          restored_30d: page.restored_30d,
        });
        setItems(page.items);
        setNextCursor(page.next_cursor);
        setStatus('ready');
      })
      .catch((caught: unknown) => {
        if (cancelled) {
          return;
        }
        setError(toApiError(caught));
        setStatus('error');
      });

    return () => {
      cancelled = true;
    };
  }, [api, customerId, customersStatus, filter, period, attempt]);

  const loadMore = async () => {
    if (nextCursor === null || loadingMore) {
      return;
    }
    const generation = generationRef.current;
    setLoadingMore(true);
    setError(null);
    try {
      const page = await api.getHistory({
        type: apiType(filter),
        from: periodToFrom(period),
        cursor: nextCursor,
      });
      if (generation !== generationRef.current) {
        return; // пока грузилась следующая страница, сменился фильтр или период
      }
      setSummary({
        available_minor: page.available_minor,
        pending_minor: page.pending_minor,
        restored_30d: page.restored_30d,
      });
      setItems((previous) => [...previous, ...page.items]);
      setNextCursor(page.next_cursor);
    } catch (caught) {
      if (generation === generationRef.current) {
        setError(toApiError(caught));
      }
    } finally {
      if (generation === generationRef.current) {
        setLoadingMore(false);
      }
    }
  };

  const visibleItems = filter === 'RESTORED' ? items.filter((item) => item.restored) : items;

  return (
    <main className="body">
      <div className="th">
        <div>
          <h2 className="h2">История операций</h2>
          <span className="mut">Каждая операция показывает, как изменился баланс</span>
        </div>
        <div className="sum3">
          <span>
            Доступно
            <b className="num">
              {summary === null ? '…' : formatMoney(summary.available_minor)}
            </b>
          </span>
          <span>
            В обработке
            <b className="num wait">
              {summary === null ? '…' : formatMoney(summary.pending_minor)}
            </b>
          </span>
          <span>
            Восстановлено сверкой
            <b className="num">
              {summary === null
                ? '…'
                : `${summary.restored_30d.count} · ${formatMoney(
                    summary.restored_30d.amount_minor,
                  )}`}
            </b>
          </span>
        </div>
      </div>

      <div className="filters">
        <div className="filter-chips" role="group" aria-label="Тип операций">
          {FILTERS.map((option) => {
            const active = filter === option.value;
            return (
              <button
                key={option.value}
                type="button"
                className={active ? 'chip on' : 'chip'}
                aria-pressed={active}
                onClick={() => {
                  setFilter(option.value);
                }}
              >
                {option.label}
              </button>
            );
          })}
        </div>
        <select
          className="rng"
          aria-label="Период"
          value={period}
          onChange={(event) => {
            setPeriod(event.target.value as PeriodValue);
          }}
        >
          <option value="30">Последние 30 дней</option>
          <option value="90">Последние 90 дней</option>
          <option value="all">За всё время</option>
        </select>
      </div>

      {status === 'loading' && (
        <p className="mut" aria-busy="true">
          Загружаем историю…
        </p>
      )}

      {status === 'error' && (
        <div className="err" role="alert">
          <b>Не удалось загрузить историю</b>
          {error?.message ?? 'Попробуйте ещё раз.'}
          <div>
            <button
              type="button"
              className="btn sec btn-small"
              onClick={() => {
                setAttempt((value) => value + 1);
              }}
            >
              Повторить
            </button>
          </div>
        </div>
      )}

      {status === 'ready' && (
        <>
          {error !== null && (
            <div className="err" role="alert">
              <b>Не удалось загрузить операции</b>
              {error.message}
            </div>
          )}
          {visibleItems.length === 0 ? (
            <p className="mut">
              {filter === 'RESTORED'
                ? nextCursor === null
                  ? 'Восстановленных операций за выбранный период нет.'
                  : 'В загруженных операциях восстановленных нет — нажмите «Показать ещё».'
                : 'Операций пока нет.'}
            </p>
          ) : (
            <div className="feed">
              {visibleItems.map((item) => (
                <HistoryCard key={`${item.type}-${item.id}`} item={item} />
              ))}
            </div>
          )}
          {nextCursor !== null && (
            <button
              type="button"
              className="btn sec load-more"
              disabled={loadingMore}
              onClick={() => {
                void loadMore();
              }}
            >
              {loadingMore ? 'Загружаем…' : 'Показать ещё'}
            </button>
          )}
        </>
      )}
    </main>
  );
}
