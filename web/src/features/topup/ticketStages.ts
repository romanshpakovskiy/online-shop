// Этапы «билета» платежа (docs/architecture.md, §4 и §11; SPEC AC-13).
// Чистая функция: этапы строятся из created_at, paid_at, credited_at и статуса пополнения.

import type { Account, Topup, TopupFailureReason } from '../../api/types';
import { formatClockTime } from '../../lib/display';
import { formatMoney } from '../../lib/money';

export type TicketStageKey = 'created' | 'paid' | 'confirm' | 'credited';
export type TicketStageState = 'done' | 'current' | 'pending' | 'failed';

export type TicketStage = {
  key: TicketStageKey;
  title: string;
  state: TicketStageState;
  /** Время этапа, пояснение или остаток «$X → $Y». */
  detail: string;
};

const FAILURE_LABELS: Record<TopupFailureReason, string> = {
  DECLINED: 'Отказ оператора',
  EXPIRED: 'Истекло время ожидания',
  NOT_FOUND: 'Оператор не знает платёж',
};

function failureDetail(reason: TopupFailureReason | null): string {
  return reason === null ? 'Не прошло' : FAILURE_LABELS[reason];
}

export function buildTicketStages(topup: Topup, account: Account | null = null): TicketStage[] {
  const hasPaid = topup.paid_at !== null;
  const hasCredited = topup.credited_at !== null || topup.status === 'CREDITED';
  const isFailed = topup.status === 'FAILED';

  const createdState: TicketStageState = 'done';
  const createdDetail = formatClockTime(topup.created_at);

  let paidState: TicketStageState;
  if (hasPaid) {
    paidState = 'done';
  } else if (isFailed) {
    paidState = 'pending';
  } else {
    paidState = 'current';
  }
  const paidDetail = hasPaid
    ? formatClockTime(topup.paid_at)
    : paidState === 'current'
      ? 'Ожидаем оплату'
      : '—';

  let confirmState: TicketStageState;
  let confirmDetail: string;
  if (hasCredited) {
    confirmState = 'done';
    confirmDetail = 'Подтверждено';
  } else if (isFailed) {
    confirmState = 'failed';
    confirmDetail = failureDetail(topup.failure_reason);
  } else if (hasPaid) {
    confirmState = 'current';
    confirmDetail = 'Ждём оператора';
  } else {
    confirmState = 'pending';
    confirmDetail = 'Ожидает оплаты';
  }

  const balanceProjection =
    account === null
      ? null
      : `${formatMoney(account.available_minor)} → ${formatMoney(
          account.available_minor + topup.amount_minor,
        )}`;

  let creditedState: TicketStageState = 'pending';
  let creditedDetail = 'Ожидаем зачисления';
  if (hasCredited) {
    creditedState = 'done';
    const creditedTime = topup.credited_at === null ? null : formatClockTime(topup.credited_at);
    creditedDetail =
      creditedTime === null
        ? (balanceProjection ?? 'Зачислено')
        : balanceProjection === null
          ? creditedTime
          : `${creditedTime} · ${balanceProjection}`;
  } else if (isFailed) {
    // Неудачный платёж баланс не меняет — не показываем «$X → $Y» как обещание зачисления.
    creditedDetail = '—';
  } else if (balanceProjection !== null) {
    creditedDetail = balanceProjection;
  }

  return [
    {
      key: 'created',
      title: 'Создан',
      state: createdState,
      detail: createdDetail,
    },
    {
      key: 'paid',
      title: 'Оплачен',
      state: paidState,
      detail: paidDetail,
    },
    {
      key: 'confirm',
      title: 'Подтверждение',
      state: confirmState,
      detail: confirmDetail,
    },
    {
      key: 'credited',
      title: 'Зачислено',
      state: creditedState,
      detail: creditedDetail,
    },
  ];
}
