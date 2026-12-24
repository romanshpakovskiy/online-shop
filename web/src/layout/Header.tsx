// Шапка по мокапу design/mockups/variant-4.html: знак магазина без названия,
// навигация «Каталог, Заказы, Баланс, История», плашка баланса, аватар с переключателем покупателя.

import { Link, useLocation } from 'react-router';
import { formatMoney } from '../lib/money';
import { useCustomer } from '../state/customer-context';
import { CustomerSwitcher } from './CustomerSwitcher';
import { Icon } from './icons';

const NAV_ITEMS = [
  { to: '/', label: 'Каталог', match: '/' },
  { to: '/orders', label: 'Заказы', match: '/orders' },
  { to: '/balance/top-up', label: 'Баланс', match: '/balance/top-up' },
  { to: '/balance/history', label: 'История', match: '/balance/history' },
] as const;

export function Header() {
  const { pathname } = useLocation();
  const { account, accountStatus } = useCustomer();

  return (
    <header className="top">
      <Link to="/" className="logo" aria-label="На главную">
        <i>
          <Icon name="bag" />
        </i>
      </Link>
      <nav aria-label="Разделы магазина">
        {NAV_ITEMS.map((item) => {
          const active =
            item.match === '/'
              ? pathname === '/'
              : pathname === item.match || pathname.startsWith(`${item.match}/`);
          return (
            <Link
              key={item.to}
              to={item.to}
              className={active ? 'on' : undefined}
              aria-current={active ? 'page' : undefined}
            >
              {item.label}
            </Link>
          );
        })}
      </nav>
      <span className="bpill">
        {accountStatus === 'error' ? (
          <span>Баланс недоступен</span>
        ) : (
          <>
            <span>Баланс</span>
            <b className="num">{account ? formatMoney(account.available_minor) : '…'}</b>
            {account !== null && account.pending_minor > 0 && (
              <em>+ {formatMoney(account.pending_minor)} в обработке</em>
            )}
          </>
        )}
      </span>
      <CustomerSwitcher />
    </header>
  );
}
