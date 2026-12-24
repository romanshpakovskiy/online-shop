import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Topup } from '../../api/types';
import { CustomerProvider } from '../../state/customer';
import { TopupPage } from './TopupPage';

type FetchCall = [RequestInfo | URL, RequestInit | undefined];

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const CUSTOMERS = [{ id: 'roman', name: 'Роман', initials: 'РС' }];
const ACCOUNT = {
  customer: CUSTOMERS[0],
  available_minor: 2000,
  pending_minor: 5000,
};

const CREATED_TOPUP: Topup = {
  id: 't1',
  customer_id: 'roman',
  amount_minor: 5000,
  method: 'APPLE_PAY',
  status: 'PROCESSING',
  source: null,
  failure_reason: null,
  reconciliation_run_id: null,
  created_at: '2026-12-24T09:58:04Z',
  paid_at: null,
  credited_at: null,
  failed_at: null,
};

function renderTopup(initialPath = '/balance/top-up') {
  return render(
    <MemoryRouter initialEntries={[initialPath]}>
      <CustomerProvider>
        <Routes>
          <Route path="/balance/top-up" element={<TopupPage />} />
          <Route path="/balance/top-up/:id" element={<div>Экран билета</div>} />
        </Routes>
      </CustomerProvider>
    </MemoryRouter>,
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Пополнение баланса', () => {
  it('невалидная сумма 1–4 подсвечивает поле, не применяя общий класс .err', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderTopup();

    const input = await screen.findByRole('textbox', { name: /Сумма пополнения/ });
    fireEvent.change(input, { target: { value: '4' } });

    expect(screen.getByText('Минимальная сумма — $5,00.')).toBeTruthy();
    const amountBox = document.querySelector('.amount') as HTMLElement;
    expect(amountBox.className).toContain('invalid');
    expect(amountBox.classList.contains('err')).toBe(false);
  });

  it('шаг 1 показывает превью «После подтверждения» и ведёт на шаг оплаты', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderTopup();

    expect(await screen.findByText('$120,00')).toBeTruthy();
    expect(screen.getByText('Сейчас на балансе')).toBeTruthy();
    expect(screen.getByText('После подтверждения')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Перейти к пополнению · $50,00' })).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: '$100' }));
    expect(screen.getByText('$170,00')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Перейти к пополнению · $100,00' }));

    expect(await screen.findByRole('heading', { name: 'Пополнение' })).toBeTruthy();
    expect(screen.getByText('Проверьте сумму и способ')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Пополнить · $100,00' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Назад' })).toBeTruthy();
  });

  it('?amount= из ссылки «Пополнить» задаёт сумму в минорных единицах', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderTopup('/balance/top-up?amount=6000');

    expect(await screen.findByRole('button', { name: 'Перейти к пополнению · $60,00' })).toBeTruthy();
    expect(await screen.findByText('$130,00')).toBeTruthy();
  });

  it('?amount= ниже минимального пополнения поднимается до $5,00, а не читается как доллары', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderTopup('/balance/top-up?amount=300');

    expect(await screen.findByRole('button', { name: 'Перейти к пополнению · $5,00' })).toBeTruthy();
    expect(screen.getByDisplayValue('5')).toBeTruthy();
  });

  it('при 503 OPERATOR_UNAVAILABLE ошибка видна, повтор подтверждает оплату', async () => {
    let confirmCalls = 0;
    const fetchMock = vi.fn(
      (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const url = String(input);
        if (url.endsWith('/customers')) {
          return Promise.resolve(jsonResponse(CUSTOMERS));
        }
        if (url.endsWith('/account')) {
          return Promise.resolve(jsonResponse(ACCOUNT));
        }
        if (url === '/api/topups' && init?.method === 'POST') {
          return Promise.resolve(jsonResponse(CREATED_TOPUP, 201));
        }
        if (url === '/api/topups/t1/confirm' && init?.method === 'POST') {
          confirmCalls += 1;
          if (confirmCalls === 1) {
            return Promise.resolve(
              jsonResponse(
                { code: 'OPERATOR_UNAVAILABLE', message: 'Оператор недоступен' },
                503,
              ),
            );
          }
          return Promise.resolve(
            jsonResponse({ ...CREATED_TOPUP, paid_at: '2026-12-24T09:58:11Z' }),
          );
        }
        return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    renderTopup();

    fireEvent.click(await screen.findByRole('button', { name: 'Перейти к пополнению · $50,00' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Пополнить · $50,00' }));

    expect(await screen.findByText('Платёжный оператор недоступен')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Пополнить · $50,00' }));

    expect(await screen.findByText('Экран билета')).toBeTruthy();
    expect(confirmCalls).toBe(2);

    const createCalls = (fetchMock.mock.calls as FetchCall[]).filter(
      ([input, init]) => String(input) === '/api/topups' && init?.method === 'POST',
    );
    expect(createCalls).toHaveLength(1);
    expect(JSON.parse(String(createCalls[0][1]?.body))).toEqual({
      amount_minor: 5000,
      method: 'APPLE_PAY',
    });
  });

  it('при сбое создания повтор использует тот же Idempotency-Key', async () => {
    let createCalls = 0;
    const fetchMock = vi.fn(
      (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const url = String(input);
        if (url.endsWith('/customers')) {
          return Promise.resolve(jsonResponse(CUSTOMERS));
        }
        if (url.endsWith('/account')) {
          return Promise.resolve(jsonResponse(ACCOUNT));
        }
        if (url === '/api/topups' && init?.method === 'POST') {
          createCalls += 1;
          if (createCalls === 1) {
            return Promise.reject(new TypeError('Failed to fetch'));
          }
          return Promise.resolve(jsonResponse(CREATED_TOPUP, 201));
        }
        if (url === '/api/topups/t1/confirm' && init?.method === 'POST') {
          return Promise.resolve(
            jsonResponse({ ...CREATED_TOPUP, paid_at: '2026-12-24T09:58:11Z' }),
          );
        }
        return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    renderTopup();

    fireEvent.click(await screen.findByRole('button', { name: 'Перейти к пополнению · $50,00' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Пополнить · $50,00' }));
    expect(await screen.findByText('Сервис недоступен')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Пополнить · $50,00' }));

    expect(await screen.findByText('Экран билета')).toBeTruthy();
    await waitFor(() => {
      expect(createCalls).toBe(2);
    });

    const createHttpCalls = (fetchMock.mock.calls as FetchCall[]).filter(
      ([input, init]) => String(input) === '/api/topups' && init?.method === 'POST',
    );
    const firstKey = (createHttpCalls[0][1]?.headers as Headers).get('Idempotency-Key');
    const secondKey = (createHttpCalls[1][1]?.headers as Headers).get('Idempotency-Key');
    expect(firstKey).toBeTruthy();
    expect(secondKey).toBe(firstKey);
  });
});
