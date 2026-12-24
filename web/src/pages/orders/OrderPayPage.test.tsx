import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Order } from '../../api/types';
import { Header } from '../../layout/Header';
import { CustomerProvider } from '../../state/customer';
import { OrderPayPage } from './OrderPayPage';

type FetchCall = [RequestInfo | URL, RequestInit | undefined];

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const CUSTOMERS = [{ id: 'roman', name: 'Роман', initials: 'РС' }];

const ORDER: Order = {
  id: '1049',
  customer_id: 'roman',
  status: 'NEW',
  items: [
    { title: 'Беспроводные наушники', amount_minor: 4800 },
    { title: 'Чехол для наушников', amount_minor: 3200 },
  ],
  total_minor: 8000,
  created_at: '2026-12-24T09:41:07Z',
  paid_at: null,
};

function accountBody(availableMinor: number, pendingMinor: number) {
  return {
    customer: CUSTOMERS[0],
    available_minor: availableMinor,
    pending_minor: pendingMinor,
  };
}

function renderOrderPay(withHeader = false) {
  return render(
    <MemoryRouter initialEntries={['/orders/1049/pay']}>
      <CustomerProvider>
        {withHeader && <Header />}
        <Routes>
          <Route path="/orders/:id/pay" element={<OrderPayPage />} />
          <Route path="/orders" element={<div>Список заказов</div>} />
          <Route path="/balance/history" element={<div>История</div>} />
          <Route path="/balance/top-up" element={<div>Пополнение</div>} />
        </Routes>
      </CustomerProvider>
    </MemoryRouter>,
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Оплата заказа', () => {
  it('AC-11 — панель нехватки считает недостающую сумму', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(accountBody(2000, 5000)));
      }
      if (url === '/api/orders/1049' && (init?.method ?? 'GET') === 'GET') {
        return Promise.resolve(jsonResponse(ORDER));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderOrderPay();

    expect(await screen.findByText('Недостаточно средств')).toBeTruthy();
    const needPanel = screen.getByText('Недостаточно средств').closest('.need') as HTMLElement;
    expect(within(needPanel).getByText('$60,00')).toBeTruthy();
    expect(within(needPanel).queryByText('$10,00')).toBeNull();
    expect(within(needPanel).getByText('Доступно $20,00')).toBeTruthy();
    expect(within(needPanel).getByText('Нужно $80,00')).toBeTruthy();

    const topUpLink = within(needPanel).getByRole('link', { name: 'Пополнить на $60,00' });
    expect(topUpLink.getAttribute('href')).toBe('/balance/top-up?amount=6000');
    expect(screen.getByText('Беспроводные наушники')).toBeTruthy();
    expect(screen.getByText('Чехол для наушников')).toBeTruthy();
    expect(screen.getByText('Итого')).toBeTruthy();
  });

  it('при достаточном балансе оплата повторяет запрос с тем же Idempotency-Key и обновляет шапку', async () => {
    let accountCalls = 0;
    let paymentCalls = 0;

    const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        accountCalls += 1;
        return Promise.resolve(jsonResponse(accountCalls === 1 ? accountBody(10000, 0) : accountBody(2000, 0)));
      }
      if (url === '/api/orders/1049' && (init?.method ?? 'GET') === 'GET') {
        return Promise.resolve(jsonResponse(ORDER));
      }
      if (url === '/api/orders/1049/payment' && init?.method === 'POST') {
        paymentCalls += 1;
        if (paymentCalls === 1) {
          return Promise.reject(new TypeError('Failed to fetch'));
        }
        return Promise.resolve(
          jsonResponse(
            { ...ORDER, status: 'PAID', paid_at: '2026-12-24T09:42:00Z' },
            201,
          ),
        );
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderOrderPay(true);

    const payButton = await screen.findByRole('button', { name: 'Оплатить · $80,00' });
    fireEvent.click(payButton);

    expect(await screen.findByText('Не удалось оплатить заказ')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Оплатить · $80,00' }));

    expect(await screen.findByText(/Заказ оплачен с внутреннего баланса/)).toBeTruthy();
    await waitFor(() => {
      expect(screen.getByText('$20,00')).toBeTruthy();
    });
    await waitFor(() => {
      expect(accountCalls).toBeGreaterThanOrEqual(2);
    });

    const paymentHttpCalls = (fetchMock.mock.calls as FetchCall[]).filter(
      ([input, init]) =>
        String(input) === '/api/orders/1049/payment' && init?.method === 'POST',
    );
    expect(paymentHttpCalls).toHaveLength(2);
    const firstKey = (paymentHttpCalls[0][1]?.headers as Headers).get('Idempotency-Key');
    const secondKey = (paymentHttpCalls[1][1]?.headers as Headers).get('Idempotency-Key');
    expect(firstKey).toBeTruthy();
    expect(secondKey).toBe(firstKey);
  });

  it('409 INSUFFICIENT_FUNDS показывает панель нехватки с недостающей суммой из ошибки', async () => {
    let accountCalls = 0;

    const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        accountCalls += 1;
        return Promise.resolve(jsonResponse(accountCalls === 1 ? accountBody(10000, 0) : accountBody(2000, 5000)));
      }
      if (url === '/api/orders/1049' && (init?.method ?? 'GET') === 'GET') {
        return Promise.resolve(jsonResponse(ORDER));
      }
      if (url === '/api/orders/1049/payment' && init?.method === 'POST') {
        return Promise.resolve(
          jsonResponse(
            {
              code: 'INSUFFICIENT_FUNDS',
              message: 'Недостаточно средств',
              details: { missing_minor: 6000 },
            },
            409,
          ),
        );
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderOrderPay();

    fireEvent.click(await screen.findByRole('button', { name: 'Оплатить · $80,00' }));

    expect(await screen.findByText('Недостаточно средств')).toBeTruthy();
    const needPanel = screen.getByText('Недостаточно средств').closest('.need') as HTMLElement;
    const link = within(needPanel).getByRole('link', { name: 'Пополнить на $60,00' });
    expect(link.getAttribute('href')).toBe('/balance/top-up?amount=6000');
  });
});
