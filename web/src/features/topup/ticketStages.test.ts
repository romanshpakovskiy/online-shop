import { describe, expect, it } from 'vitest';
import type { Account, Topup } from '../../api/types';
import { buildTicketStages } from './ticketStages';

const ACCOUNT: Account = {
  customer: { id: 'roman', name: 'Роман', initials: 'РС' },
  available_minor: 2000,
  pending_minor: 5000,
};

const BASE_TOPUP: Topup = {
  id: '86012',
  customer_id: 'roman',
  amount_minor: 5000,
  method: 'GOOGLE_PAY',
  status: 'PROCESSING',
  source: null,
  failure_reason: null,
  reconciliation_run_id: null,
  created_at: '2026-12-24T09:58:04Z',
  paid_at: '2026-12-24T09:58:11Z',
  credited_at: null,
  failed_at: null,
};

const CLOCK = /^\d{2}:\d{2}:\d{2}$/;

describe('этапы билета', () => {
  it('AC-13 — этапы билета строятся из времени создания, оплаты и зачисления', () => {
    const processing = buildTicketStages(BASE_TOPUP, ACCOUNT);

    expect(processing.map((stage) => stage.title)).toEqual([
      'Создан',
      'Оплачен',
      'Подтверждение',
      'Зачислено',
    ]);
    expect(processing.map((stage) => stage.state)).toEqual([
      'done',
      'done',
      'current',
      'pending',
    ]);
    expect(processing[0].detail).toMatch(CLOCK);
    expect(processing[1].detail).toMatch(CLOCK);
    expect(processing[2].detail).toBe('Ждём оператора');
    expect(processing[3].detail).toBe('$20,00 → $70,00');

    const credited = buildTicketStages(
      {
        ...BASE_TOPUP,
        status: 'CREDITED',
        source: 'WEBHOOK',
        credited_at: '2026-12-24T09:58:20Z',
      },
      ACCOUNT,
    );
    expect(credited.map((stage) => stage.state)).toEqual([
      'done',
      'done',
      'done',
      'done',
    ]);
    expect(credited[0].detail).toMatch(CLOCK);
    expect(credited[1].detail).toMatch(CLOCK);
    expect(credited[3].detail).toContain('$20,00 → $70,00');
    expect(credited[3].detail).toMatch(/\d{2}:\d{2}:\d{2}/);

    const unpaid = buildTicketStages(
      { ...BASE_TOPUP, paid_at: null },
      ACCOUNT,
    );
    expect(unpaid[1].state).toBe('current');
    expect(unpaid[1].detail).toBe('Ожидаем оплату');
    expect(unpaid[2].state).toBe('pending');

    const failed = buildTicketStages(
      {
        ...BASE_TOPUP,
        status: 'FAILED',
        failure_reason: 'DECLINED',
        failed_at: '2026-12-24T09:59:00Z',
      },
      ACCOUNT,
    );
    expect(failed[2].state).toBe('failed');
    expect(failed[2].detail).toBe('Отказ оператора');
    expect(failed[3].state).toBe('pending');
    expect(failed[3].detail).toBe('—');
  });
});
