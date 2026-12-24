// Оплата заказа с внутреннего баланса (SPEC §5, AC-09, AC-11):
// шаги «Заказ → Оплата → Готово», состав и итог, панель «Недостаточно средств»
// с недостающей суммой (суммы в обработке не учитываются) и ссылкой на пополнение.

import { useEffect, useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import type { Order } from '../../api/types';
import { createIdempotencyKey } from '../../features/topup/topupForm';
import { Icon } from '../../layout/icons';
import { Steps } from '../../layout/Steps';
import { formatEventTimeSeconds } from '../../lib/display';
import { formatMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';
import type { LoadStatus } from '../../state/customer-context';

const ORDER_STEPS = ['Заказ', 'Оплата', 'Готово'];

type PaymentError = {
  title: string;
  text: string;
};

function toApiError(caught: unknown): ApiError {
  return caught instanceof ApiError
    ? caught
    : new ApiError(0, 'UNKNOWN', 'Не удалось загрузить заказ.');
}

function missingFromDetails(details: Record<string, unknown> | null): number | null {
  if (details === null) {
    return null;
  }
  const raw = details['missing_minor'];
  return typeof raw === 'number' && Number.isFinite(raw) && raw > 0 ? raw : null;
}

export function OrderPayPage() {
  const { id } = useParams<{ id: string }>();
  const { api, customer, customersStatus, account, accountStatus, refreshAccount } = useCustomer();
  const customerId = customer?.id ?? null;

  const [order, setOrder] = useState<Order | null>(null);
  const [orderStatus, setOrderStatus] = useState<LoadStatus>('loading');
  const [loadError, setLoadError] = useState<ApiError | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [submitting, setSubmitting] = useState(false);
  const [paymentError, setPaymentError] = useState<PaymentError | null>(null);
  const [declinedMissingMinor, setDeclinedMissingMinor] = useState<number | null>(null);
  const keyRef = useRef<{ orderId: string; key: string } | null>(null);

  useEffect(() => {
    if (id === undefined) {
      setOrder(null);
      setOrderStatus('error');
      setLoadError(new ApiError(404, 'NOT_FOUND', 'Заказ не найден.'));
      return;
    }
    if (customerId === null) {
      setOrder(null);
      if (customersStatus === 'error') {
        setOrderStatus('error');
        setLoadError(new ApiError(0, 'CUSTOMERS_UNAVAILABLE', 'Не удалось загрузить покупателя.'));
      } else if (customersStatus === 'ready') {
        setOrderStatus('error');
        setLoadError(new ApiError(0, 'CUSTOMER_REQUIRED', 'Покупатель не выбран.'));
      } else {
        setOrderStatus('loading');
        setLoadError(null);
      }
      return;
    }

    let cancelled = false;
    setOrderStatus('loading');
    setLoadError(null);
    setPaymentError(null);
    setDeclinedMissingMinor(null);

    api
      .getOrder(id)
      .then((data) => {
        if (cancelled) {
          return;
        }
        setOrder(data);
        setOrderStatus('ready');
      })
      .catch((caught: unknown) => {
        if (cancelled) {
          return;
        }
        setOrder(null);
        setLoadError(toApiError(caught));
        setOrderStatus('error');
      });

    return () => {
      cancelled = true;
    };
  }, [api, id, customerId, customersStatus, attempt]);

  const paymentKeyFor = (orderId: string): string => {
    if (keyRef.current === null || keyRef.current.orderId !== orderId) {
      keyRef.current = { orderId, key: createIdempotencyKey() };
    }
    return keyRef.current.key;
  };

  const handlePay = async () => {
    if (order === null) {
      return;
    }
    setSubmitting(true);
    setPaymentError(null);
    try {
      const paid = await api.payOrder(order.id, paymentKeyFor(order.id));
      setOrder(paid);
      setDeclinedMissingMinor(null);
      void refreshAccount();
    } catch (caught) {
      if (caught instanceof ApiError && caught.code === 'INSUFFICIENT_FUNDS') {
        const missing =
          missingFromDetails(caught.details) ??
          Math.max(0, order.total_minor - (account?.available_minor ?? 0));
        setDeclinedMissingMinor(missing > 0 ? missing : null);
        void refreshAccount();
        return;
      }
      if (caught instanceof ApiError && caught.code === 'ORDER_ALREADY_PAID') {
        try {
          const fresh = await api.getOrder(order.id);
          setOrder(fresh);
          void refreshAccount();
        } catch {
          setPaymentError({
            title: 'Заказ уже оплачен',
            text: 'Обновите страницу, чтобы увидеть его статус.',
          });
        }
        return;
      }
      if (caught instanceof ApiError) {
        setPaymentError({ title: 'Не удалось оплатить заказ', text: caught.message });
      } else {
        setPaymentError({
          title: 'Не удалось оплатить заказ',
          text: 'Попробуйте ещё раз. Повтор с тем же ключом не спишет деньги дважды.',
        });
      }
    } finally {
      setSubmitting(false);
    }
  };

  const available = account?.available_minor ?? 0;
  const pending = account?.pending_minor ?? 0;
  const total = order?.total_minor ?? 0;
  const computedMissing =
    account !== null && available < total ? total - available : null;
  // Свежий баланс важнее запомненного ответа 409: после пополнения панель
  // нехватки должна исчезнуть, а не спорить с доступной суммой.
  const stripeMissing =
    accountStatus === 'ready' && account !== null ? computedMissing : declinedMissingMinor;

  const availablePercent =
    total > 0 ? Math.min(100, Math.max(0, (available / total) * 100)) : 0;
  const neededPercent = Math.max(0, 100 - availablePercent);

  return (
    <main className="body">
      <Steps items={ORDER_STEPS} current={order?.status === 'PAID' ? 2 : 1} />
      <section className="card">
        <div className="chead">
          <h2>Оплата заказа{id === undefined ? '' : ` №${id}`}</h2>
          {order !== null && (
            <span className="mut num">{formatEventTimeSeconds(order.created_at)}</span>
          )}
        </div>

        {orderStatus === 'loading' && (
          <p className="mut mt" aria-busy="true">
            Загружаем заказ…
          </p>
        )}

        {orderStatus === 'error' && (
          <>
            <div className="err" role="alert">
              <b>Не удалось загрузить заказ</b>
              {loadError?.message ?? 'Попробуйте ещё раз.'}
            </div>
            <div className="acts">
              <button
                type="button"
                className="btn pri"
                onClick={() => {
                  setAttempt((value) => value + 1);
                }}
              >
                Повторить
              </button>
              <Link className="btn sec" to="/orders">
                К заказам
              </Link>
            </div>
          </>
        )}

        {orderStatus === 'ready' && order !== null && (
          <>
            <div className="split2 mt">
              <div>
                {order.items.map((item, index) => (
                  <div className="ol" key={`${item.title}-${index}`}>
                    <span>{item.title}</span>
                    <b className="num">{formatMoney(item.amount_minor)}</b>
                  </div>
                ))}
                <div className="ol total">
                  <span>Итого</span>
                  <b className="num">{formatMoney(order.total_minor)}</b>
                </div>
                <div className="paym">
                  <Icon name="wallet" />
                  <div>
                    <b>Внутренний баланс</b>
                    <span className="num">
                      {account === null
                        ? accountStatus === 'error'
                          ? 'Баланс недоступен'
                          : 'Доступно …'
                        : `Доступно ${formatMoney(available)}${
                            pending > 0 ? ` · ещё ${formatMoney(pending)} в обработке` : ''
                          }`}
                    </span>
                  </div>
                </div>
              </div>

              <div>
                {order.status === 'PAID' && (
                  <div className="pay-done">
                    <span className="pill ok">
                      <i className="dot" aria-hidden="true" />
                      Оплачен
                    </span>
                    <p className="mut mt">
                      Заказ оплачен с внутреннего баланса
                      {order.paid_at === null
                        ? ''
                        : ` ${formatEventTimeSeconds(order.paid_at)}`}
                      . Сумма списана с баланса.
                    </p>
                    <div className="acts">
                      <Link className="btn pri" to="/orders">
                        К заказам
                      </Link>
                      <Link className="btn sec" to="/balance/history">
                        История операций
                      </Link>
                    </div>
                  </div>
                )}

                {order.status === 'NEW' && accountStatus === 'loading' && (
                  <p className="mut" aria-busy="true">
                    Загружаем баланс…
                  </p>
                )}

                {order.status === 'NEW' && accountStatus === 'error' && (
                  <>
                    <div className="err" role="alert">
                      <b>Не удалось загрузить баланс</b>
                      Не получилось проверить доступную сумму. Попробуйте ещё раз.
                    </div>
                    <button
                      type="button"
                      className="btn sec"
                      onClick={() => {
                        void refreshAccount();
                      }}
                    >
                      Повторить
                    </button>
                  </>
                )}

                {order.status === 'NEW' &&
                  accountStatus === 'ready' &&
                  stripeMissing !== null &&
                  stripeMissing > 0 && (
                  <div className="need">
                    <b>Недостаточно средств</b>
                    <p>
                      Не хватает <b className="num">{formatMoney(stripeMissing)}</b>. Заказ не
                      оплачен, баланс не изменился.
                    </p>
                    {pending > 0 && (
                      <p>
                        В обработке <b className="num">{formatMoney(pending)}</b> — эти средства
                        пока недоступны для оплаты.
                      </p>
                    )}
                    <div className="barv" aria-hidden="true">
                      <i style={{ width: `${availablePercent}%` }} />
                      <em style={{ width: `${neededPercent}%` }} />
                    </div>
                    <div className="lbl">
                      <span className="num">Доступно {formatMoney(available)}</span>
                      <span className="num">Нужно {formatMoney(total)}</span>
                    </div>
                    <Link
                      className="btn pri wide"
                      to={`/balance/top-up?amount=${stripeMissing}`}
                    >
                      Пополнить на {formatMoney(stripeMissing)}
                    </Link>
                  </div>
                )}

                {order.status === 'NEW' &&
                  accountStatus === 'ready' &&
                  stripeMissing === null && (
                    <div className="pay-action">
                      <p className="mut">
                        Спишем {formatMoney(total)} с внутреннего баланса. После оплаты останется{' '}
                        <b className="num">{formatMoney(Math.max(0, available - total))}</b>.
                      </p>
                      <button
                        type="button"
                        className="btn pri wide"
                        disabled={submitting}
                        onClick={() => {
                          void handlePay();
                        }}
                      >
                        {submitting ? 'Оплачиваем…' : `Оплатить · ${formatMoney(total)}`}
                      </button>
                    </div>
                  )}
              </div>
            </div>

            {paymentError !== null && (
              <div className="err" role="alert">
                <b>{paymentError.title}</b>
                {paymentError.text}
              </div>
            )}
          </>
        )}
      </section>
    </main>
  );
}
