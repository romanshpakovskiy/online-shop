import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiClient, ApiError } from './client';

type FetchLike = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

function jsonResponse(
  body: unknown,
  status = 200,
  headers: Record<string, string> = {},
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('ApiClient', () => {
  it('подставляет базовый путь /api и X-Customer-Id из состояния покупателя', async () => {
    const fetchMock = vi.fn<FetchLike>(async () =>
      jsonResponse([{ id: 'roman', name: 'Роман', initials: 'РС' }]),
    );
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => 'roman');

    await client.getCustomers();

    const [input, init] = fetchMock.mock.calls[0];
    expect(String(input)).toBe('/api/customers');
    expect((init!.headers as Headers).get('X-Customer-Id')).toBe('roman');
  });

  it('без выбранного покупателя заголовок X-Customer-Id не ставится', async () => {
    const fetchMock = vi.fn<FetchLike>(async () => jsonResponse([]));
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => null);

    await client.getCustomers();

    const [, init] = fetchMock.mock.calls[0];
    expect((init!.headers as Headers).get('X-Customer-Id')).toBeNull();
  });

  it('каждый POST получает ключ идемпотентности', async () => {
    const fetchMock = vi.fn<FetchLike>(async () => jsonResponse({}, 201));
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => 'roman');

    await client.request('/topups', { method: 'POST', body: { amount_minor: 5000 } });

    const [, init] = fetchMock.mock.calls[0];
    const headers = init!.headers as Headers;
    expect(headers.get('Idempotency-Key')).toMatch(
      /^[\da-f]{8}-[\da-f]{4}-[\da-f]{4}-[\da-f]{4}-[\da-f]{12}$/i,
    );
    expect(headers.get('Content-Type')).toBe('application/json');
    expect(init!.body).toBe(JSON.stringify({ amount_minor: 5000 }));
  });

  it('явный ключ идемпотентности передаётся без изменений', async () => {
    const fetchMock = vi.fn<FetchLike>(async () => jsonResponse({}, 201));
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => null);

    await client.request('/topups', {
      method: 'POST',
      body: {},
      idempotencyKey: 'fixed-key',
    });

    const [, init] = fetchMock.mock.calls[0];
    expect((init!.headers as Headers).get('Idempotency-Key')).toBe('fixed-key');
  });

  it('ошибка API превращается в ApiError со стабильным кодом и деталями', async () => {
    const fetchMock = vi.fn<FetchLike>(async () =>
      jsonResponse(
        {
          code: 'INSUFFICIENT_FUNDS',
          message: 'Недостаточно средств',
          details: { missing_minor: 6000 },
        },
        409,
      ),
    );
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => 'roman');

    const error = await client
      .request('/orders/1049/payment', { method: 'POST' })
      .catch((caught: unknown) => caught);

    expect(error).toBeInstanceOf(ApiError);
    const apiError = error as ApiError;
    expect(apiError.status).toBe(409);
    expect(apiError.code).toBe('INSUFFICIENT_FUNDS');
    expect(apiError.message).toBe('Недостаточно средств');
    expect(apiError.details).toEqual({ missing_minor: 6000 });
  });

  it('сбой сети даёт понятный код NETWORK, а не падение', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<FetchLike>(() => Promise.reject(new TypeError('Failed to fetch'))),
    );
    const client = new ApiClient(() => 'roman');

    const error = await client.request('/account').catch((caught: unknown) => caught);

    expect(error).toBeInstanceOf(ApiError);
    const apiError = error as ApiError;
    expect(apiError.status).toBe(0);
    expect(apiError.code).toBe('NETWORK');
    expect(apiError.message).toContain('Сервис недоступен');
  });

  it('If-None-Match уходит в запрос, ETag возвращается в результате', async () => {
    const fetchMock = vi.fn<FetchLike>(async () =>
      jsonResponse({ id: '1', status: 'PROCESSING' }, 200, { ETag: '"v2"' }),
    );
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => 'roman');

    const result = await client.request<{ id: string; status: string }>('/topups/1', {
      ifNoneMatch: '"v1"',
    });

    const [, init] = fetchMock.mock.calls[0];
    expect((init!.headers as Headers).get('If-None-Match')).toBe('"v1"');
    expect(result.status).toBe(200);
    expect(result.data).toEqual({ id: '1', status: 'PROCESSING' });
    expect(result.etag).toBe('"v2"');
  });

  it('ответ 304 не содержит тела', async () => {
    const fetchMock = vi.fn<FetchLike>(
      async () => new Response(null, { status: 304, headers: { ETag: '"v2"' } }),
    );
    vi.stubGlobal('fetch', fetchMock);
    const client = new ApiClient(() => 'roman');

    const result = await client.request<{ id: string }>('/topups/1', { ifNoneMatch: '"v2"' });

    expect(result.status).toBe(304);
    expect(result.data).toBeNull();
    expect(result.etag).toBe('"v2"');
  });
});
