// Шапка и состояние покупателя: баланс после загрузки, понятное состояние при недоступном API,
// переключение покупателя с сохранением выбора в localStorage.

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Header } from '../layout/Header';
import { CustomerProvider } from './customer';

const CUSTOMERS = [
  { id: 'roman', name: 'Роман', initials: 'РС' },
  { id: 'alice', name: 'Алиса', initials: 'А' },
];

const ACCOUNTS: Record<string, unknown> = {
  roman: {
    customer: { id: 'roman', name: 'Роман', initials: 'РС' },
    available_minor: 2000,
    pending_minor: 5000,
  },
  alice: {
    customer: { id: 'alice', name: 'Алиса', initials: 'А' },
    available_minor: 25000,
    pending_minor: 0,
  },
};

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

type FetchCall = [RequestInfo | URL, RequestInit | undefined];

function installHappyFetch(): ReturnType<typeof vi.fn> {
  return vi.fn((input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    const customerId = (init?.headers as Headers).get('X-Customer-Id');
    if (url.endsWith('/customers')) {
      return Promise.resolve(jsonResponse(CUSTOMERS));
    }
    if (url.endsWith('/account')) {
      const body = ACCOUNTS[customerId ?? ''];
      return body === undefined
        ? Promise.resolve(jsonResponse({}, 404))
        : Promise.resolve(jsonResponse(body));
    }
    return Promise.resolve(jsonResponse({}, 404));
  });
}

function renderHeader(): void {
  render(
    <MemoryRouter>
      <CustomerProvider>
        <Header />
      </CustomerProvider>
    </MemoryRouter>,
  );
}

describe('Header и состояние покупателя', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('после загрузки шапка показывает баланс, сумму в обработке и инициалы покупателя', async () => {
    vi.stubGlobal('fetch', installHappyFetch());

    renderHeader();

    expect(await screen.findByText('$20,00')).toBeTruthy();
    expect(screen.getByText('+ $50,00 в обработке')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Каталог' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Заказы' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Баланс' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'История' })).toBeTruthy();
    expect(screen.getByRole('button', { name: /Сменить покупателя/ })?.textContent).toContain('РС');
  });

  it('при недоступном API шапка показывает понятное состояние и не падает', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.reject(new TypeError('Failed to fetch'))));

    renderHeader();

    expect(await screen.findByText('Баланс недоступен')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Сменить покупателя' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Баланс' })).toBeTruthy();
  });

  it('выбор покупателя сохраняется в localStorage, баланс перезагружается с новым X-Customer-Id', async () => {
    const fetchMock = installHappyFetch();
    vi.stubGlobal('fetch', fetchMock);

    renderHeader();
    await screen.findByText('$20,00');

    fireEvent.click(screen.getByRole('button', { name: /Сменить покупателя/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Алиса' }));

    await waitFor(() => {
      expect(screen.getByText('$250,00')).toBeTruthy();
    });
    expect(window.localStorage.getItem('shop.customer-id')).toBe('alice');
    expect(screen.queryByText('+ $50,00 в обработке')).toBeNull();

    const accountCalls = (fetchMock.mock.calls as FetchCall[]).filter(
      ([input]) => String(input).endsWith('/account'),
    );
    const last = accountCalls[accountCalls.length - 1];
    expect((last[1]?.headers as Headers).get('X-Customer-Id')).toBe('alice');
  });
});
