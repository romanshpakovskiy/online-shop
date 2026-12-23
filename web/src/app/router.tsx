// Каркас приложения и маршруты (T-04). Экраны-заглушки заменяются в T-09.

import { BrowserRouter, Outlet, Route, Routes } from 'react-router';
import { Header } from '../layout/Header';
import { SvgSymbols } from '../layout/icons';
import { Placeholder } from '../pages/Placeholder';
import { CustomerProvider } from '../state/customer';

function AppLayout() {
  return (
    <div className="app">
      <SvgSymbols />
      <Header />
      <Outlet />
    </div>
  );
}

export function AppRoot() {
  return (
    <BrowserRouter>
      <CustomerProvider>
        <Routes>
          <Route element={<AppLayout />}>
            <Route
              path="/"
              element={<Placeholder title="Каталог" note="Каталог не входит в задание." />}
            />
            <Route
              path="/balance/top-up"
              element={
                <Placeholder
                  title="Пополнение: шаг 1 — Сумма и способ"
                  note="Экран появится в задаче T-09."
                />
              }
            />
            <Route
              path="/balance/top-up/:id"
              element={
                <Placeholder
                  title="Пополнение: шаг 3 — Статус платежа"
                  note="Экран появится в задаче T-09."
                />
              }
            />
            <Route
              path="/balance/history"
              element={
                <Placeholder title="История операций" note="Экран появится в задаче T-09." />
              }
            />
            <Route
              path="/orders"
              element={<Placeholder title="Заказы" note="Экран появится в задаче T-09." />}
            />
            <Route
              path="/orders/:id/pay"
              element={<Placeholder title="Оплата заказа" note="Экран появится в задаче T-09." />}
            />
            <Route
              path="*"
              element={
                <Placeholder
                  title="Страница не найдена"
                  note="Такого адреса нет. Вернитесь по навигации в шапке."
                />
              }
            />
          </Route>
        </Routes>
      </CustomerProvider>
    </BrowserRouter>
  );
}
