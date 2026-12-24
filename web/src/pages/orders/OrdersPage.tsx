// Список заказов покупателя — GET /api/orders. Оплата заказа с внутреннего баланса
// открывается на /orders/:id/pay (SPEC §5).

import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '../../api/client';
import type { Order } from '../../api/types';
import { Icon } from '../../layout/icons';
import { formatEventTime } from '../../lib/display';
import { formatMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';
import type { LoadStatus } from '../../state/customer-context';

function toApiError(caught: unknown): ApiError {
  return caught instanceof ApiError
    ? caught
    : new ApiError(0, 'UNKNOWN', 'Не удалось загрузить заказы.');
}

function positionsLabel(count: number): string {
  const mod10 = count % 10;
  const mod100 = count % 100;
  if (mod10 === 1 && mod100 !== 11) {
    return `${count} позиция`;
  }
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
    return `${count} позиции`;
  }
  return `${count} позиций`;
}

export function OrdersPage() {
  const { api, customer, customersStatus } = useCustomer();
  const customerId = customer?.id ?? null;

  const [orders, setOrders] = useState<Order[]>([]);
  const [status, setStatus] = useState<LoadStatus>('loading');
  const [error, setError] = useState<ApiError | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (customerId === null) {
      setOrders([]);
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
    setStatus('loading');
    setError(null);

    api
      .getOrders()
      .then((list) => {
        if (cancelled) {
          return;
        }
        setOrders(list);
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
  }, [api, customerId, customersStatus, attempt]);

  return (
    <main className="body">
      <div className="th">
        <div>
          <h2 className="h2">Заказы</h2>
          <span className="mut">Оплата с внутреннего баланса</span>
        </div>
      </div>

      <div className="mt">
        {status === 'loading' && (
          <p className="mut" aria-busy="true">
            Загружаем заказы…
          </p>
        )}

        {status === 'error' && (
          <div className="err" role="alert">
            <b>Не удалось загрузить заказы</b>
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

        {status === 'ready' &&
          (orders.length === 0 ? (
            <p className="mut">Заказов пока нет.</p>
          ) : (
            <div className="feed">
              {orders.map((order) => (
                <article
                  className={`ev order-card ${order.status === 'PAID' ? 'paid' : 'unpaid'}`}
                  key={order.id}
                >
                  <Icon name="bag" />
                  <div className="evc">
                    <div className="l1">
                      <b>Заказ №{order.id}</b>
                      <span className={order.status === 'PAID' ? 'pill ok' : 'pill wait'}>
                        <i className="dot" aria-hidden="true" />
                        {order.status === 'PAID' ? 'Оплачен' : 'Не оплачен'}
                      </span>
                    </div>
                    <span>
                      {positionsLabel(order.items.length)} · создан{' '}
                      {formatEventTime(order.created_at)}
                    </span>
                  </div>
                  <b className="num">{formatMoney(order.total_minor)}</b>
                  {order.status === 'NEW' && (
                    <div className="ba order-action">
                      <Link className="btn sec btn-small" to={`/orders/${order.id}/pay`}>
                        Оплатить
                      </Link>
                    </div>
                  )}
                </article>
              ))}
            </div>
          ))}
      </div>
    </main>
  );
}
