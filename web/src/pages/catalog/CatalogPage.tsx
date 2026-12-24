// Каталог товаров витрины: реальные позиции из GET /api/products.

import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router';
import { ApiError } from '../../api/client';
import type { Product } from '../../api/types';
import { formatMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';
import type { LoadStatus } from '../../state/customer-context';

function toApiError(caught: unknown): ApiError {
  return caught instanceof ApiError
    ? caught
    : new ApiError(0, 'UNKNOWN', 'Не удалось загрузить каталог.');
}

export function CatalogPage() {
  const { api, customer } = useCustomer();
  const navigate = useNavigate();
  const [products, setProducts] = useState<Product[]>([]);
  const [status, setStatus] = useState<LoadStatus>('loading');
  const [error, setError] = useState<ApiError | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [submittingId, setSubmittingId] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    setStatus('loading');
    setError(null);

    api
      .getProducts()
      .then((list) => {
        if (cancelled) {
          return;
        }
        setProducts(list);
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
  }, [api, attempt]);

  const buy = async (product: Product) => {
    setSubmittingId(product.id);
    setActionError(null);
    try {
      const order = await api.createOrder(product.id);
      navigate(`/orders/${order.id}/pay`);
    } catch (caught) {
      setActionError(
        caught instanceof ApiError ? caught.message : 'Не удалось оформить заказ. Попробуйте ещё раз.',
      );
    } finally {
      setSubmittingId(null);
    }
  };

  return (
    <main className="body">
      <div className="th">
        <div>
          <h2 className="h2">Каталог</h2>
          <span className="mut">Товары демо-магазина — оплата заказа с внутреннего баланса</span>
        </div>
      </div>

      <div className="mt">
        {status === 'loading' && (
          <p className="mut" aria-busy="true">
            Загружаем каталог…
          </p>
        )}

        {status === 'error' && (
          <div className="err" role="alert">
            <b>Не удалось загрузить каталог</b>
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

        {actionError !== null && (
          <div className="err" role="alert">
            <b>Не удалось оформить заказ</b>
            {actionError}
          </div>
        )}

        {status === 'ready' &&
          (products.length === 0 ? (
            <p className="mut">Каталог пока пуст.</p>
          ) : (
            <div className="catalog-grid">
              {products.map((product) => {
                const submitting = submittingId === product.id;
                return (
                  <article className="product-card" key={product.id}>
                    <div className="product-head">
                      <span className="product-cat">{product.category}</span>
                      <span className="product-mark" aria-hidden="true">
                        {product.title.slice(0, 1)}
                      </span>
                    </div>
                    <h3>{product.title}</h3>
                    <p>{product.description}</p>
                    <b className="num product-price">{formatMoney(product.price_minor)}</b>
                    <button
                      type="button"
                      className="btn pri product-buy"
                      disabled={customer === null || submittingId !== null}
                      onClick={() => {
                        void buy(product);
                      }}
                    >
                      {submitting ? 'Оформляем…' : 'Купить'}
                    </button>
                  </article>
                );
              })}
            </div>
          ))}
      </div>
    </main>
  );
}
