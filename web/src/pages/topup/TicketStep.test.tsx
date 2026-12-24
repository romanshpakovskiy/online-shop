import { render, screen } from '@testing-library/react';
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
  });
});
