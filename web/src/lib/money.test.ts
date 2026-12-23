import { afterEach, describe, expect, it } from 'vitest';
import { formatMoney, formatSignedMoney } from './money';

// money formats minor units (T-04)
describe('money formats minor units', () => {
  afterEach(() => {
    expect.hasAssertions();
  });

  it('2000 → $20,00', () => {
    expect(formatMoney(2000)).toBe('$20,00');
  });

  it('ноль → $0,00', () => {
    expect(formatMoney(0)).toBe('$0,00');
  });

  it('размен меньше доллара → $0,05', () => {
    expect(formatMoney(5)).toBe('$0,05');
  });

  it('группировка разрядов → $1 234,56', () => {
    expect(formatMoney(123456)).toBe('$1 234,56');
  });

  it('отрицательная сумма → −$80,00', () => {
    expect(formatMoney(-8000)).toBe('−$80,00');
  });

  it('сумма со знаком: приход → + $50,00', () => {
    expect(formatSignedMoney(5000)).toBe('+ $50,00');
  });

  it('сумма со знаком: списание → − $80,00', () => {
    expect(formatSignedMoney(-8000)).toBe('− $80,00');
  });

  it('сумма со знаком: ноль без плюса и минуса', () => {
    expect(formatSignedMoney(0)).toBe('$0,00');
  });
});
