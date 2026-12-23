// Деньги хранятся в минорных единицах (docs/architecture.md, §5).
// В интерфейсе — знак «$» и число в формате ru-RU с двумя знаками: 2000 → «$20,00».

const MINOR_PER_UNIT = 100;

/** Целые минорные единицы → «$20,00». Отрицательная сумма — «−$80,00» (минус U+2212). */
export function formatMoney(minor: number): string {
  const sign = minor < 0 ? '−' : '';
  const abs = Math.abs(Math.trunc(minor));
  const units = Math.floor(abs / MINOR_PER_UNIT);
  const cents = String(abs % MINOR_PER_UNIT).padStart(2, '0');
  // Группировка разрядов как в ru-RU; неразрывные пробелы заменяем на обычные.
  const grouped = units.toLocaleString('ru-RU').replace(/[\u00A0\u202F]/g, ' ');
  return `${sign}$${grouped},${cents}`;
}

/** Сумма со знаком для истории: приход «+ $50,00», списание «− $80,00». */
export function formatSignedMoney(minor: number): string {
  if (minor === 0) {
    return formatMoney(0);
  }
  return `${minor > 0 ? '+ ' : '− '}${formatMoney(Math.abs(minor))}`;
}
