// Форматирование времени и подписи способов оплаты для экранов T-09.
// Время в API — ISO-8601 UTC; показываем в локальном времени браузера.

const timeFormat = new Intl.DateTimeFormat('ru-RU', {
  hour: '2-digit',
  minute: '2-digit',
});

const timeSecondsFormat = new Intl.DateTimeFormat('ru-RU', {
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
});

const dateFormat = new Intl.DateTimeFormat('ru-RU', {
  day: '2-digit',
  month: '2-digit',
  year: 'numeric',
});

function parseDate(iso: string): Date | null {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date;
}

function startOfDay(date: Date): number {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();
}

/** Время этапа билета: «12:58:04» (или «—», если времени нет). */
export function formatClockTime(iso: string | null): string {
  if (iso === null) {
    return '—';
  }
  const date = parseDate(iso);
  return date === null ? '—' : timeSecondsFormat.format(date);
}

/** Время операции в истории: «Сегодня, 12:58», «Вчера, 18:20» или «24.12.2026, 12:58». */
export function formatEventTime(iso: string): string {
  const date = parseDate(iso);
  if (date === null) {
    return iso;
  }
  return formatDayAndTime(date, timeFormat);
}

/** Время с секундами для шапки заказа/билета: «Сегодня, 12:41:07». */
export function formatEventTimeSeconds(iso: string): string {
  const date = parseDate(iso);
  if (date === null) {
    return iso;
  }
  return formatDayAndTime(date, timeSecondsFormat);
}

function formatDayAndTime(date: Date, time: Intl.DateTimeFormat): string {
  const now = new Date();
  const dayDiff = Math.round((startOfDay(now) - startOfDay(date)) / 86_400_000);
  const timeText = time.format(date);
  if (dayDiff === 0) {
    return `Сегодня, ${timeText}`;
  }
  if (dayDiff === 1) {
    return `Вчера, ${timeText}`;
  }
  return `${dateFormat.format(date)}, ${timeText}`;
}

const METHOD_LABELS: Record<string, string> = {
  APPLE_PAY: 'Apple Pay',
  GOOGLE_PAY: 'Google Pay',
  CARD: 'Карта',
};

/** Человеческая подпись способа оплаты; неизвестные строки API показываем как есть. */
export function paymentMethodLabel(method: string | null | undefined): string | null {
  if (method === null || method === undefined || method === '') {
    return null;
  }
  return METHOD_LABELS[method] ?? method;
}
