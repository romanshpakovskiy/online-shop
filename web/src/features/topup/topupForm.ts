// Форма пополнения: пределы суммы, разбор ввода и префилла ?amount= (SPEC §5, AC-01/AC-13).
// Деньги — в минорных единицах; в поле ввода пользователь видит доллары.

export const MIN_TOPUP_MINOR = 500;
export const MAX_TOPUP_MINOR = 200_000;

export const TOPUP_STEPS = ['Сумма и способ', 'Оплата', 'Статус'] as const;

export const AMOUNT_PRESETS_MINOR = [1000, 2500, 5000, 10_000, 20_000] as const;

/** «50» → 5000, «50,5» → 5050, «50.50» → 5050; иначе null. */
export function parseAmountInput(raw: string): number | null {
  const value = raw.trim().replace(/\s+/g, '').replace(',', '.');
  if (!/^\d+([.]\d{1,2})?$/.test(value)) {
    return null;
  }
  const [whole, fraction = ''] = value.split('.');
  const cents = Number(fraction.padEnd(2, '0').slice(0, 2));
  const minor = Number(whole) * 100 + cents;
  return Number.isSafeInteger(minor) ? minor : null;
}

/** 5000 → «50», 5050 → «50,50» — значение для поля ввода в долларах. */
export function minorToInput(minor: number): string {
  const whole = Math.floor(minor / 100);
  const cents = minor % 100;
  return cents === 0 ? String(whole) : `${whole},${String(cents).padStart(2, '0')}`;
}

/**
 * Префилл ?amount= для ссылки «Пополнить на $X» из оплаты заказа.
 * Параметр всегда в минорных единицах (6000 → $60,00); сумма ниже минимума
 * поднимается до MIN_TOPUP_MINOR, выше максимума — опускается до MAX_TOPUP_MINOR.
 */
export function parsePrefillAmount(raw: string | null): number | null {
  if (raw === null || raw.trim() === '') {
    return null;
  }
  const text = raw.trim();
  if (!/^\d+$/.test(text)) {
    return null;
  }
  const value = Number(text);
  if (!Number.isSafeInteger(value)) {
    return null;
  }
  return Math.min(MAX_TOPUP_MINOR, Math.max(MIN_TOPUP_MINOR, value));
}

/** Текст ошибки для поля суммы или null, если сумма допустима. */
export function amountError(raw: string, minor: number | null): string | null {
  if (raw.trim() === '') {
    return 'Введите сумму пополнения.';
  }
  if (minor === null) {
    return 'Введите сумму цифрами, например 50.';
  }
  if (minor < MIN_TOPUP_MINOR) {
    return 'Минимальная сумма — $5,00.';
  }
  if (minor > MAX_TOPUP_MINOR) {
    return 'Максимальная сумма — $2 000,00.';
  }
  return null;
}

/** Ключ идемпотентности: crypto.randomUUID с запасным вариантом для небезопасного контекста. */
export function createIdempotencyKey(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`;
}
