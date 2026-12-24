// Текущий демо-покупатель: список из GET /api/customers, выбор сохраняется в localStorage,
// баланс из GET /api/account. Сбой API не роняет приложение: шапка показывает понятное состояние.

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { ApiClient } from '../api/client';
import type { Account, Customer } from '../api/types';
import { CustomerContext } from './customer-context';
import type { CustomerContextValue, LoadStatus } from './customer-context';

const STORAGE_KEY = 'shop.customer-id';

function readStoredCustomerId(): string | null {
  try {
    return window.localStorage.getItem(STORAGE_KEY);
  } catch {
    return null; // localStorage может быть недоступен
  }
}

function storeCustomerId(id: string): void {
  try {
    window.localStorage.setItem(STORAGE_KEY, id);
  } catch {
    // без localStorage выбор просто не сохраняется
  }
}

// Изменяемая область текущего покупателя: клиент API читает идентификатор в момент запроса.
// Значение мутируется только внутри замыкания через методы — из обработчиков и эффектов,
// не во время рендера.
function createCustomerScope() {
  let customerId: string | null = null;
  return {
    getCustomerId: (): string | null => customerId,
    setCustomerId: (id: string | null): void => {
      customerId = id;
    },
  };
}

export function CustomerProvider({ children }: { children: ReactNode }) {
  const scope = useMemo(() => createCustomerScope(), []);
  const accountRequestRef = useRef(0);
  const [customers, setCustomers] = useState<Customer[]>([]);
  const [customersStatus, setCustomersStatus] = useState<LoadStatus>('loading');
  const [customerId, setCustomerId] = useState<string | null>(null);
  const [account, setAccount] = useState<Account | null>(null);
  const [accountStatus, setAccountStatus] = useState<LoadStatus>('loading');

  const api = useMemo(() => new ApiClient(scope.getCustomerId), [scope]);

  const applyCustomer = useCallback(
    (id: string | null) => {
      scope.setCustomerId(id);
      setCustomerId(id);
    },
    [scope],
  );

  const loadAccount = useCallback(async () => {
    const request = ++accountRequestRef.current;
    setAccountStatus('loading');
    try {
      const data = await api.getAccount();
      if (request !== accountRequestRef.current) {
        return; // пришёл ответ по устаревшему выбору покупателя
      }
      setAccount(data);
      setAccountStatus('ready');
    } catch {
      if (request !== accountRequestRef.current) {
        return;
      }
      setAccount(null);
      setAccountStatus('error');
    }
  }, [api]);

  const loadCustomers = useCallback(async () => {
    setCustomersStatus('loading');
    try {
      const list = await api.getCustomers();
      setCustomers(list);
      setCustomersStatus('ready');
      const stored = readStoredCustomerId();
      const next =
        stored !== null && list.some((item) => item.id === stored)
          ? stored
          : (list[0]?.id ?? null);
      if (next !== scope.getCustomerId()) {
        applyCustomer(next);
      }
      void loadAccount();
    } catch {
      setCustomersStatus('error');
      // Выбор мог сохраниться в localStorage: попробуем загрузить баланс без списка.
      if (scope.getCustomerId() !== null) {
        void loadAccount();
      } else {
        setAccount(null);
        setAccountStatus('error');
      }
    }
  }, [api, applyCustomer, loadAccount, scope]);

  useEffect(() => {
    void loadCustomers();
  }, [loadCustomers]);

  const selectCustomer = useCallback(
    (id: string) => {
      if (id === scope.getCustomerId()) {
        return;
      }
      applyCustomer(id);
      storeCustomerId(id);
      void loadAccount();
    },
    [applyCustomer, loadAccount, scope],
  );

  const reload = useCallback(() => {
    void loadCustomers();
  }, [loadCustomers]);

  const refreshAccount = useCallback(async () => {
    await loadAccount();
  }, [loadAccount]);

  const value = useMemo<CustomerContextValue>(
    () => ({
      customers,
      customersStatus,
      customer: customers.find((item) => item.id === customerId) ?? null,
      account,
      accountStatus,
      selectCustomer,
      reload,
      refreshAccount,
      api,
    }),
    [
      customers,
      customersStatus,
      customerId,
      account,
      accountStatus,
      selectCustomer,
      reload,
      refreshAccount,
      api,
    ],
  );

  return <CustomerContext.Provider value={value}>{children}</CustomerContext.Provider>;
}
