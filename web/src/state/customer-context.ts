// Контекст покупателя: тип значения, контекст и хук. Провайдер — в customer.tsx.

import { createContext, useContext } from 'react';
import type { ApiClient } from '../api/client';
import type { Account, Customer } from '../api/types';

export type LoadStatus = 'loading' | 'ready' | 'error';

export type CustomerContextValue = {
  /** Список демо-покупателей из GET /api/customers. */
  customers: Customer[];
  customersStatus: LoadStatus;
  /** Текущий покупатель; null, пока список не загружен или загрузка не удалась. */
  customer: Customer | null;
  /** Баланс текущего покупателя из GET /api/account. */
  account: Account | null;
  accountStatus: LoadStatus;
  /** Выбрать другого покупателя; выбор сохраняется в localStorage. */
  selectCustomer: (id: string) => void;
  /** Повторить загрузку после сбоя. */
  reload: () => void;
  /** Перечитать баланс текущего покупателя (например, после оплаты заказа или зачисления). */
  refreshAccount: () => Promise<void>;
  /** Клиент API, который сам подставляет актуальный X-Customer-Id. */
  api: ApiClient;
};

export const CustomerContext = createContext<CustomerContextValue | null>(null);

/** Хук для шапки и экранов: текущий покупатель и его баланс. */
export function useCustomer(): CustomerContextValue {
  const value = useContext(CustomerContext);
  if (value === null) {
    throw new Error('useCustomer вызван вне CustomerProvider');
  }
  return value;
}
