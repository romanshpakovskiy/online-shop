import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Topup } from '../../api/types';
import { CustomerProvider } from '../../state/customer';
import { TicketStep } from './TicketStep';

function jsonResponse(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

const CUSTOMERS = [{ id: 'roman', name: 'Роман', initials: 'РС' }];

const CREDITED_TOPUP: Topup = {
  id: '86012',
  customer_id: 'roman',
  amount_minor: 5000,
  method: 'GOOGLE_PAY',
  status: 'CREDITED',
  source: 'WEBHOOK',
  failure_reason: null,
  reconciliation_run_id: null,
  created_at: '2026-12-24T09:58:04Z',
  paid_at: '2026-12-24T09:58:11Z',
  credited_at: '2026-12-24T09:58:20Z',
  failed_at: null,
};

const PROCESSING_TOPUP: Topup = {
  ...CREDITED_TOPUP,
  status: 'PROCESSING',
  source: null,
  credited_at: null,
};

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Билет пополнения', () => {
  it('уже зачисленный билет показывает остаток до зачисления по текущему балансу', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        // Баланс уже включает зачисленные $50,00.
        return Promise.resolve(
          jsonResponse({
            customer: CUSTOMERS[0],
            available_minor: 7000,
            pending_minor: 0,
          }),
        );
      }
      if (url === '/api/topups/86012') {
        return Promise.resolve(jsonResponse(CREDITED_TOPUP, 200, { ETag: '"v3"' }));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    render(
      <MemoryRouter>
        <CustomerProvider>
          <TicketStep topupId="86012" pollIntervalMs={1000} />
        </CustomerProvider>
      </MemoryRouter>,
    );

    expect(await screen.findByText(/\$20,00 → \$70,00/)).toBeTruthy();
    expect(screen.getAllByText('Зачислено').length).toBeGreaterThanOrEqual(1);
    expect(screen.queryByText(/\$70,00 → \$120,00/)).toBeNull();
    expect(screen.getByRole('link', { name: 'Вернуться в магазин' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Проверить сейчас' })).toBeNull();
  });

  it('клик «Проверить сейчас» показывает спиннер до терминального статуса и шлёт один POST', async () => {
    let releaseCredit = false;
    let refreshCalls = 0;
    const fetchMock = vi.fn(
      (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const url = String(input);
        if (url.endsWith('/customers')) {
          return Promise.resolve(jsonResponse(CUSTOMERS));
        }
        if (url.endsWith('/account')) {
          return Promise.resolve(
            jsonResponse({
              customer: CUSTOMERS[0],
              available_minor: 2000,
              pending_minor: 5000,
            }),
          );
        }
        if (url === '/api/topups/86012') {
          return Promise.resolve(
            jsonResponse(releaseCredit ? CREDITED_TOPUP : PROCESSING_TOPUP, 200, {
              ETag: releaseCredit ? '"v2"' : '"v1"',
            }),
          );
        }
        if (url === '/api/topups/86012/refresh' && init?.method === 'POST') {
          refreshCalls += 1;
          return Promise.resolve(jsonResponse(PROCESSING_TOPUP));
        }
        return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    render(
      <MemoryRouter>
        <CustomerProvider>
          <TicketStep topupId="86012" pollIntervalMs={20} checkTimeoutMs={5000} />
        </CustomerProvider>
      </MemoryRouter>,
    );

    await screen.findByText('Обновляется автоматически');
    fireEvent.click(screen.getByRole('button', { name: 'Проверить сейчас' }));

    const checkingButton = await screen.findByRole('button', { name: /Проверяем/ });
    expect((checkingButton as HTMLButtonElement).disabled).toBe(true);
    expect(checkingButton.querySelector('.spinner')).toBeTruthy();
    expect(refreshCalls).toBe(1);

    // POST вернул PROCESSING — спиннер остаётся, идёт штатный опрос раз в секунду.
    await new Promise((resolve) => {
      setTimeout(resolve, 50);
    });
    expect(screen.getByRole('button', { name: /Проверяем/ })).toBeTruthy();
    expect(refreshCalls).toBe(1);

    releaseCredit = true;
    expect(await screen.findByText('Зачислено')).toBeTruthy();
    await waitFor(() => {
      expect(screen.queryByRole('button', { name: 'Проверить сейчас' })).toBeNull();
      expect(document.querySelector('.spinner')).toBeNull();
    });
    expect(screen.getByRole('link', { name: 'Вернуться в магазин' })).toBeTruthy();
    expect(refreshCalls).toBe(1);
  });

  it('таймаут снимает спиннер и показывает сообщение о будущей автоматической сверке', async () => {
    let refreshCalls = 0;
    const fetchMock = vi.fn(
      (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const url = String(input);
        if (url.endsWith('/customers')) {
          return Promise.resolve(jsonResponse(CUSTOMERS));
        }
        if (url.endsWith('/account')) {
          return Promise.resolve(
            jsonResponse({
              customer: CUSTOMERS[0],
              available_minor: 2000,
              pending_minor: 5000,
            }),
          );
        }
        if (url === '/api/topups/86012') {
          return Promise.resolve(jsonResponse(PROCESSING_TOPUP, 200, { ETag: '"v1"' }));
        }
        if (url === '/api/topups/86012/refresh' && init?.method === 'POST') {
          refreshCalls += 1;
          return Promise.resolve(jsonResponse(PROCESSING_TOPUP));
        }
        return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    render(
      <MemoryRouter>
        <CustomerProvider>
          <TicketStep topupId="86012" pollIntervalMs={1000} checkTimeoutMs={30} />
        </CustomerProvider>
      </MemoryRouter>,
    );

    await screen.findByText('Обновляется автоматически');
    fireEvent.click(screen.getByRole('button', { name: 'Проверить сейчас' }));
    expect(await screen.findByRole('button', { name: /Проверяем/ })).toBeTruthy();

    expect(
      await screen.findByText('Оператор ещё не подтвердил — проверим автоматически'),
    ).toBeTruthy();
    const button = screen.getByRole('button', { name: 'Проверить сейчас' }) as HTMLButtonElement;
    expect(button.disabled).toBe(false);
    expect(button.querySelector('.spinner')).toBeNull();
    expect(refreshCalls).toBe(1);
  });

  it('ошибка 503 снимает спиннер и показывает ошибку', async () => {
    let refreshCalls = 0;
    const fetchMock = vi.fn(
      (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const url = String(input);
        if (url.endsWith('/customers')) {
          return Promise.resolve(jsonResponse(CUSTOMERS));
        }
        if (url.endsWith('/account')) {
          return Promise.resolve(
            jsonResponse({
              customer: CUSTOMERS[0],
              available_minor: 2000,
              pending_minor: 5000,
            }),
          );
        }
        if (url === '/api/topups/86012') {
          return Promise.resolve(jsonResponse(PROCESSING_TOPUP, 200, { ETag: '"v1"' }));
        }
        if (url === '/api/topups/86012/refresh' && init?.method === 'POST') {
          refreshCalls += 1;
          return Promise.resolve(
            jsonResponse(
              { code: 'OPERATOR_UNAVAILABLE', message: 'Платёжный оператор недоступен.' },
              503,
            ),
          );
        }
        return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    render(
      <MemoryRouter>
        <CustomerProvider>
          <TicketStep topupId="86012" pollIntervalMs={1000} checkTimeoutMs={5000} />
        </CustomerProvider>
      </MemoryRouter>,
    );

    await screen.findByText('Обновляется автоматически');
    fireEvent.click(screen.getByRole('button', { name: 'Проверить сейчас' }));

    expect(await screen.findByText('Не удалось обновить статус')).toBeTruthy();
    expect(screen.getByText('Платёжный оператор недоступен.')).toBeTruthy();
    const button = screen.getByRole('button', { name: 'Проверить сейчас' }) as HTMLButtonElement;
    expect(button.disabled).toBe(false);
    expect(button.querySelector('.spinner')).toBeNull();
    expect(refreshCalls).toBe(1);
  });
});
