// Каркас приложения и маршруты (T-04, T-09).

import { BrowserRouter, Outlet, Route, Routes } from 'react-router';
import { Header } from '../layout/Header';
import { SvgSymbols } from '../layout/icons';
import { HistoryPage } from '../pages/history/HistoryPage';
import { OrderPayPage } from '../pages/orders/OrderPayPage';
import { OrdersPage } from '../pages/orders/OrdersPage';
import { Placeholder } from '../pages/Placeholder';
import { TopupPage } from '../pages/topup/TopupPage';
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
            <Route path="/balance/top-up" element={<TopupPage />} />
            <Route path="/balance/top-up/:id" element={<TopupPage />} />
            <Route path="/balance/history" element={<HistoryPage />} />
            <Route path="/orders" element={<OrdersPage />} />
            <Route path="/orders/:id/pay" element={<OrderPayPage />} />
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
