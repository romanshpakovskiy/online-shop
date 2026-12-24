import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { CustomerProvider } from '../../state/customer';
import { CatalogPage } from './CatalogPage';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const CUSTOMERS = [{ id: 'roman', name: 'Роман', initials: 'Р' }];
const ACCOUNT = {
  customer: CUSTOMERS[0],
  available_minor: 10000,
  pending_minor: 0,
};
const PRODUCTS = [
  {
    id: '1',
    slug: 'wireless-headphones',
    title: 'Беспроводные наушники',
    description: 'Наложные наушники с активным шумоподавлением.',
    category: 'Аудио',
    price_minor: 4800,
  },
  {
    id: '3',
    slug: 'mechanical-keyboard',
    title: 'Механическая клавиатура',
    description: 'Компактная клавиатура 75% с hot-swap переключателями.',
    category: 'Периферия',
    price_minor: 8000,
  },
];

function renderCatalog() {
  return render(
    <MemoryRouter initialEntries={['/']}>
      <CustomerProvider>
        <Routes>
          <Route path="/" element={<CatalogPage />} />
          <Route path="/orders/:id/pay" element={<div>Оплата заказа</div>} />
        </Routes>
      </CustomerProvider>
    </MemoryRouter>,
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Каталог товаров', () => {
  it('показывает реальные товары из GET /api/products', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      if (url === '/api/products') {
        return Promise.resolve(jsonResponse(PRODUCTS));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderCatalog();

    expect(await screen.findByText('Беспроводные наушники')).toBeTruthy();
    expect(screen.getByText('Механическая клавиатура')).toBeTruthy();
    expect(screen.getByText('Наложные наушники с активным шумоподавлением.')).toBeTruthy();
    expect(screen.getByText('$48,00')).toBeTruthy();
    expect(screen.getByText('$80,00')).toBeTruthy();
    expect(screen.getByText('Аудио')).toBeTruthy();
    expect(screen.getByText('Периферия')).toBeTruthy();
  });

  it('кнопка «Купить» создаёт заказ и открывает экран оплаты', async () => {
    const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      if (url === '/api/products') {
        return Promise.resolve(jsonResponse(PRODUCTS));
      }
      if (url === '/api/orders' && init?.method === 'POST') {
        return Promise.resolve(
          jsonResponse(
            {
              id: '77',
              customer_id: 'roman',
              status: 'NEW',
              items: [{ title: 'Беспроводные наушники', amount_minor: 4800 }],
              total_minor: 4800,
              created_at: '2026-12-24T10:00:00Z',
              paid_at: null,
            },
            201,
          ),
        );
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderCatalog();

    expect(await screen.findByText('Беспроводные наушники')).toBeTruthy();
    await waitFor(() => {
      expect((screen.getAllByRole('button', { name: 'Купить' })[0] as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
    fireEvent.click(screen.getAllByRole('button', { name: 'Купить' })[0]);

    expect(await screen.findByText('Оплата заказа')).toBeTruthy();
    const orderCall = fetchMock.mock.calls.find(
      ([input, init]) => String(input) === '/api/orders' && init?.method === 'POST',
    );
    expect(orderCall).toBeTruthy();
    expect(JSON.parse(String(orderCall?.[1]?.body))).toEqual({ product_id: '1' });
  });

  it('при ошибке API показывает сообщение и позволяет повторить загрузку', async () => {
    let productsCalls = 0;
    const fetchMock = vi.fn((input: RequestInfo | URL): Promise<Response> => {
      const url = String(input);
      if (url.endsWith('/customers')) {
        return Promise.resolve(jsonResponse(CUSTOMERS));
      }
      if (url.endsWith('/account')) {
        return Promise.resolve(jsonResponse(ACCOUNT));
      }
      if (url === '/api/products') {
        productsCalls += 1;
        if (productsCalls === 1) {
          return Promise.reject(new TypeError('Failed to fetch'));
        }
        return Promise.resolve(jsonResponse(PRODUCTS));
      }
      return Promise.resolve(jsonResponse({ code: 'NOT_FOUND', message: 'not found' }, 404));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderCatalog();

    expect(await screen.findByText('Не удалось загрузить каталог')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    expect(await screen.findByText('Беспроводные наушники')).toBeTruthy();
    expect(productsCalls).toBe(2);
  });
});
