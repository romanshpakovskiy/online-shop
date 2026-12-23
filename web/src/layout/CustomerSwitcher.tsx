// Переключатель демо-покупателя: аватар с инициалами и выпадающий список.
// При сбое API список можно повторить кнопкой «Повторить».

import { useEffect, useRef, useState } from 'react';
import { useCustomer } from '../state/customer-context';

export function CustomerSwitcher() {
  const { customers, customersStatus, customer, selectCustomer, reload } = useCustomer();
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);

  // Закрытие по клику вне панели и по Escape.
  useEffect(() => {
    if (!open) {
      return;
    }
    const onPointerDown = (event: Event) => {
      if (
        rootRef.current !== null &&
        event.target instanceof Node &&
        !rootRef.current.contains(event.target)
      ) {
        setOpen(false);
      }
    };
    const onKeyDown = (event: Event) => {
      if (event instanceof KeyboardEvent && event.key === 'Escape') {
        setOpen(false);
      }
    };
    document.addEventListener('pointerdown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('pointerdown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  const triggerLabel = customer
    ? `Покупатель: ${customer.name}. Сменить покупателя`
    : 'Сменить покупателя';

  return (
    <div className="userbox" ref={rootRef}>
      <button
        type="button"
        className="ava"
        aria-expanded={open}
        aria-label={triggerLabel}
        onClick={() => setOpen((wasOpen) => !wasOpen)}
      >
        {customer ? customer.initials : '··'}
      </button>
      {open && (
        <div className="menu">
          <span className="menu-title">Покупатель</span>
          {customersStatus === 'loading' && (
            <span className="note">Загрузка покупателей…</span>
          )}
          {customersStatus === 'error' && (
            <>
              <span className="note">Не удалось загрузить список покупателей.</span>
              <button
                type="button"
                className="btn sec"
                onClick={() => {
                  reload();
                }}
              >
                Повторить
              </button>
            </>
          )}
          {customersStatus === 'ready' && (
            <ul>
              {customers.map((item) => {
                const selected = item.id === customer?.id;
                return (
                  <li key={item.id}>
                    <button
                      type="button"
                      className={selected ? 'on' : undefined}
                      aria-current={selected ? 'true' : undefined}
                      onClick={() => {
                        selectCustomer(item.id);
                        setOpen(false);
                      }}
                    >
                      <span className="ava" aria-hidden="true">
                        {item.initials}
                      </span>
                      {item.name}
                    </button>
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}
