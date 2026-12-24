import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { HistoryItem, HistoryPage as HistoryPageData } from '../../api/types';
import { CustomerProvider } from '../../state/customer';
import { HistoryPage } from './HistoryPage';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const CUSTOMERS = [{ id: 'roman', name: 'Роман', initials: 'РС' }];

const ITEMS: HistoryItem[] = [
  {
    id: 't-restored',
    type: 'TOPUP',
    title: 'Пополнение №85990',
    method: 'CARD',
    status: 'CREDITED',
    amount_minor: 7500,
    balance_after_minor: 23000,
    restored: true,
    restored_at: '2026-12-24T10:31:00Z',
    reconciliation_run_id: 'run-42',
    topup_id: '85990',
    order_id: null,
    occurred_at: '2026-12-24T10:14:00Z',
  },
  {
    id: 'p-1048',
    type: 'ORDER_PAYMENT',
    title: 'Заказ №1048',
    method: null,
    status: 'SUCCEEDED',
    amount_minor: 8000,
    balance_after_minor: 2000,
    restored: false,
    restored_at: null,
    reconciliation_run_id: null,
    topup_id: null,
    order_id: '1048',
    occurred_at: '2026-12-24T09:41:00Z',
  },
  {
    id: 't-wait',
    type: 'TOPUP',
    title: 'Пополнение №86012',
    method: 'GOOGLE_PAY',
    status: 'PROCESSING',
    amount_minor: 5000,
    balance_after_minor: null,
    restored: false,
    restored_at: null,
    reconciliation_run_id: null,
    topup_id: '86012',
    order_id: null,
    occurred_at: '2026-12-24T09:58:00Z',
  },
];

const HISTORY: HistoryPageData = {
  available_minor: 2000,
  pending_minor: 5000,
  restored_30d: { count: 1, amount_minor: 7500 },
  items: ITEMS,
  next_cursor: null,
};

function renderHistory() {
  return render(
    <MemoryRouter initialEntries={['/balance/history']}>
      <CustomerProvider>
        <HistoryPage />
      </CustomerProvider>
    </MemoryRouter>,
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('История операций', () => {
  it('AC-12 — восстановленные помечены, остаток после операции виден на телефоне', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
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
      if (url.startsWith('/api/history')) {
        return Promise.resolve(jsonResponse(HISTORY));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderHistory();

    expect(await screen.findByText('Пополнение №85990')).toBeTruthy();

    // Три цифры сверху.
    const summary = document.querySelector('.sum3') as HTMLElement;
    expect(within(summary).getByText('$20,00')).toBeTruthy();
    expect(within(summary).getByText('$50,00')).toBeTruthy();
    expect(within(summary).getByText('1 · $75,00')).toBeTruthy();

    // Восстановленная карточка помечена и объясняет, каким циклом и когда восстановлена.
    const restoredCard = screen.getByText('Пополнение №85990').closest('article') as HTMLElement;
    expect(restoredCard.className).toContain('ev');
    expect(restoredCard.className).toContain('rec');
    expect(within(restoredCard).getByText('Восстановлено сверкой')).toBeTruthy();
    expect(within(restoredCard).getByText(/цикл сверки №run-42/)).toBeTruthy();
    expect(within(restoredCard).getByText('Баланс после')).toBeTruthy();
    expect(within(restoredCard).getByText('$230,00')).toBeTruthy();

    // «Баланс после» есть у каждой операции, в том числе когда остаток ещё не сформирован.
    expect(screen.getAllByText('Баланс после')).toHaveLength(3);
    const orderCard = screen.getByText('Заказ №1048').closest('article') as HTMLElement;
    expect(within(orderCard).getByText('$20,00')).toBeTruthy();
    expect(within(orderCard).getByText('− $80,00')).toBeTruthy();
    const waitCard = screen.getByText('Пополнение №86012').closest('article') as HTMLElement;
    expect(within(waitCard).getByText('Баланс после')).toBeTruthy();
    expect(within(waitCard).getByText('—')).toBeTruthy();

    // Фильтр «Восстановленные» работает локально и оставляет только восстановленные.
    fireEvent.click(screen.getByRole('button', { name: 'Восстановленные' }));
    expect(await screen.findByText('Пополнение №85990')).toBeTruthy();
    expect(screen.queryByText('Заказ №1048')).toBeNull();

    // Фильтр «Пополнения» передаёт type и from в GET /api/history.
    fireEvent.click(screen.getByRole('button', { name: 'Пополнения' }));
    await waitFor(() => {
      const historyCalls = fetchMock.mock.calls
        .map(([input]) => String(input))
        .filter((url) => url.startsWith('/api/history'));
      const last = historyCalls[historyCalls.length - 1];
      expect(last).toContain('type=TOPUP');
      expect(last).toContain('from=');
    });
  });
});
