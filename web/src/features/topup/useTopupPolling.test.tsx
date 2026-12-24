import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Topup } from '../../api/types';
import { CustomerProvider } from '../../state/customer';
import { useTopupPolling } from './useTopupPolling';

type FetchCall = [RequestInfo | URL, RequestInit | undefined];

function jsonResponse(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

const CUSTOMERS = [{ id: 'roman', name: 'Роман', initials: 'РС' }];
const ACCOUNT = {
  customer: CUSTOMERS[0],
  available_minor: 2000,
  pending_minor: 5000,
};

function topupWith(overrides: Partial<Topup>): Topup {
  return {
    id: '86012',
    customer_id: 'roman',
    amount_minor: 5000,
    method: 'GOOGLE_PAY',
    status: 'PROCESSING',
    source: null,
    failure_reason: null,
    reconciliation_run_id: null,
    created_at: '2026-12-24T09:58:04Z',
    paid_at: '2026-12-24T09:58:11Z',
    credited_at: null,
    failed_at: null,
    ...overrides,
  };
}

function Harness({ pollIntervalMs }: { pollIntervalMs: number }) {
  const { topup, status, error, refresh } = useTopupPolling('86012', { pollIntervalMs });
  return (
    <div>
      <span data-testid="state">{topup === null ? status : topup.status}</span>
      <span data-testid="error">{error?.message ?? ''}</span>
      <button
        type="button"
        onClick={() => {
          void refresh();
        }}
      >
        Проверить сейчас
      </button>
    </div>
  );
}

function baseFetch(topupHandler: (call: number, init?: RequestInit) => Promise<Response>) {
  let topupCalls = 0;
  const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    if (url.endsWith('/customers')) {
      return Promise.resolve(jsonResponse(CUSTOMERS));
    }
    if (url.endsWith('/account')) {
      return Promise.resolve(jsonResponse(ACCOUNT));
    }
    if (url === '/api/topups/86012') {
      topupCalls += 1;
      return topupHandler(topupCalls, init);
    }
    if (url === '/api/topups/86012/refresh') {
      return Promise.resolve(jsonResponse(topupWith({ status: 'CREDITED', source: 'WEBHOOK', credited_at: '2026-12-24T09:58:20Z' })));
    }
    return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
  });
  return { fetchMock, getTopupCalls: () => topupCalls };
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('опрос статуса пополнения', () => {
  it('AC-02 — билет опрашивает статус до конечного состояния и останавливается', async () => {
    const processing = topupWith({});
    const credited = topupWith({
      status: 'CREDITED',
      source: 'WEBHOOK',
      credited_at: '2026-12-24T09:58:20Z',
    });

    const { fetchMock, getTopupCalls } = baseFetch((call) => {
      if (call === 1) {
        return Promise.resolve(jsonResponse(processing, 200, { ETag: '"v1"' }));
      }
      if (call === 2) {
        return Promise.resolve(new Response(null, { status: 304, headers: { ETag: '"v1"' } }));
      }
      return Promise.resolve(jsonResponse(credited, 200, { ETag: '"v2"' }));
    });
    vi.stubGlobal('fetch', fetchMock);

    render(
      <CustomerProvider>
        <Harness pollIntervalMs={20} />
      </CustomerProvider>,
    );

    expect(await screen.findByText('CREDITED')).toBeTruthy();
    await waitFor(() => {
      expect(getTopupCalls()).toBe(3);
    });

    const topupCalls = (fetchMock.mock.calls as FetchCall[]).filter(
      ([input]) => String(input) === '/api/topups/86012',
    );
    expect((topupCalls[0][1]?.headers as Headers).get('If-None-Match')).toBeNull();
    expect((topupCalls[1][1]?.headers as Headers).get('If-None-Match')).toBe('"v1"');
    expect((topupCalls[2][1]?.headers as Headers).get('If-None-Match')).toBe('"v1"');

    await new Promise((resolve) => {
      setTimeout(resolve, 80);
    });
    expect(getTopupCalls()).toBe(3);
  });

  it('ответ 304 сохраняет предыдущее пополнение, а «Проверить сейчас» отправляет POST refresh', async () => {
    const processing = topupWith({});
    const { fetchMock, getTopupCalls } = baseFetch((call) => {
      if (call === 1) {
        return Promise.resolve(jsonResponse(processing, 200, { ETag: '"v1"' }));
      }
      return Promise.resolve(new Response(null, { status: 304, headers: { ETag: '"v1"' } }));
    });
    vi.stubGlobal('fetch', fetchMock);

    render(
      <CustomerProvider>
        <Harness pollIntervalMs={15} />
      </CustomerProvider>,
    );

    await waitFor(() => {
      expect(getTopupCalls()).toBeGreaterThanOrEqual(2);
    });
    expect(screen.getByTestId('state').textContent).toBe('PROCESSING');
    expect(screen.getByTestId('error').textContent).toBe('');

    fireEvent.click(screen.getByRole('button', { name: 'Проверить сейчас' }));
    expect(await screen.findByText('CREDITED')).toBeTruthy();
    const refreshCalls = (fetchMock.mock.calls as FetchCall[]).filter(
      ([input]) => String(input) === '/api/topups/86012/refresh',
    );
    expect(refreshCalls).toHaveLength(1);
    expect(refreshCalls[0][1]?.method).toBe('POST');

    // После ручной проверки, вернувшей конечный статус, опрос остановлен.
    const callsAfterRefresh = getTopupCalls();
    await new Promise((resolve) => {
      setTimeout(resolve, 60);
    });
    expect(getTopupCalls()).toBe(callsAfterRefresh);
  });
});
