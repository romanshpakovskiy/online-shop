// Шаг 3 «Статус» — «билет» платежа (SPEC §5, AC-02, AC-13).
// Опрос идёт через useTopupPolling; этапы строятся из created_at / paid_at / credited_at.

import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import type { Account, Topup } from '../../api/types';
import { buildTicketStages } from '../../features/topup/ticketStages';
import { TOPUP_STEPS } from '../../features/topup/topupForm';
import { useTopupPolling } from '../../features/topup/useTopupPolling';
import { Icon } from '../../layout/icons';
import { Steps } from '../../layout/Steps';
import { formatEventTime, paymentMethodLabel } from '../../lib/display';
import { formatMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';

type TicketStepProps = {
  topupId: string;
  /** Для тестов: интервал опроса; по умолчанию 1000 мс. */
  pollIntervalMs?: number;
  /** Для тестов: таймаут ожидания «Проверить сейчас»; по умолчанию 30 секунд. */
  checkTimeoutMs?: number;
};

function failureDescription(topup: Topup): string {
  switch (topup.failure_reason) {
    case 'DECLINED':
      return 'Оператор отклонил платёж.';
    case 'EXPIRED':
      return 'Истекло время ожидания подтверждения.';
    case 'NOT_FOUND':
      return 'Оператор не нашёл платёж.';
    default:
      return 'Платёж не прошёл.';
  }
}

function stageClassName(state: ReturnType<typeof buildTicketStages>[number]['state']): string {
  switch (state) {
    case 'done':
      return 'stg done';
    case 'current':
      return 'stg cur';
    case 'failed':
      return 'stg failed';
    default:
      return 'stg';
  }
}

export function TicketStep({ topupId, pollIntervalMs, checkTimeoutMs }: TicketStepProps) {
  const { account, refreshAccount } = useCustomer();
  const { topup, status, error, checking, checkTimedOut, refresh } = useTopupPolling(topupId, {
    ...(pollIntervalMs === undefined ? {} : { pollIntervalMs }),
    ...(checkTimeoutMs === undefined ? {} : { checkTimeoutMs }),
  });

  // Остаток до зачисления: после CREDITED обновляем баланс в шапке,
  // а этап «Зачислено» показывает «$X → $Y» по состоянию до зачисления.
  const [accountBeforeCredit, setAccountBeforeCredit] = useState<Account | null>(null);
  const refreshedForRef = useRef<string | null>(null);

  useEffect(() => {
    if (topup !== null && topup.status === 'PROCESSING' && account !== null) {
      setAccountBeforeCredit((previous) => previous ?? account);
    }
  }, [topup, account]);

  useEffect(() => {
    if (topup !== null && topup.status === 'CREDITED' && refreshedForRef.current !== topup.id) {
      refreshedForRef.current = topup.id;
      void refreshAccount();
    }
  }, [topup, refreshAccount]);

  if (topup === null) {
    const isNotFound = error?.status === 404;
    return (
      <main className="body">
        <Steps items={[...TOPUP_STEPS]} current={2} />
        <section className="card">
          {status === 'error' ? (
            <>
              <div className="err" role="alert">
                <b>{isNotFound ? 'Пополнение не найдено' : 'Не удалось загрузить платёж'}</b>
                {error?.message ?? 'Попробуйте ещё раз.'}
              </div>
              <div className="acts">
                <button
                  type="button"
                  className="btn pri"
                  disabled={checking}
                  aria-busy={checking}
                  onClick={() => {
                    void refresh();
                  }}
                >
                  {checking ? (
                    <>
                      <span className="spinner" aria-hidden="true" />
                      Проверяем…
                    </>
                  ) : (
                    'Проверить сейчас'
                  )}
                </button>
                <Link className="btn sec" to="/balance/top-up">
                  К пополнению
                </Link>
              </div>
              {checkTimedOut && (
                <p className="check-note" role="status">
                  Оператор ещё не подтвердил — проверим автоматически
                </p>
              )}
            </>
          ) : (
            <p className="mut" aria-busy="true">
              Загружаем платёж…
            </p>
          )}
        </section>
      </main>
    );
  }

  let stagesAccount = account;
  if (topup.status === 'CREDITED') {
    if (accountBeforeCredit !== null) {
      stagesAccount = accountBeforeCredit;
    } else if (account !== null) {
      // Открыли билет уже после зачисления: текущий баланс включает пополнение,
      // поэтому остаток до зачисления восстанавливаем вычитанием суммы.
      stagesAccount = {
        ...account,
        available_minor: Math.max(0, account.available_minor - topup.amount_minor),
      };
    }
  }
  const stages = buildTicketStages(topup, stagesAccount);
  const method = paymentMethodLabel(topup.method) ?? topup.method;
  const isProcessing = topup.status === 'PROCESSING';

  let statusSummary: string;
  if (topup.status === 'CREDITED') {
    statusSummary =
      topup.source === 'RECONCILIATION'
        ? 'Сумма зачислена на баланс сверкой с оператором.'
        : 'Сумма зачислена на баланс по данным оператора.';
  } else if (topup.status === 'FAILED') {
    statusSummary = `${failureDescription(topup)} Баланс не изменился.`;
  } else if (topup.paid_at === null) {
    statusSummary = 'Платёж создан, но оплата ещё не подтверждена.';
  } else {
    statusSummary = 'Ожидаем подтверждения оператора — обычно это занимает до 30 секунд.';
  }

  return (
    <main className="body">
      <Steps items={[...TOPUP_STEPS]} current={2} />
      <section className="card">
        <div className="tk-top">
          {isProcessing && (
            <span className="live">
              <i aria-hidden="true" />
              Обновляется автоматически
            </span>
          )}
          {topup.status === 'CREDITED' && (
            <span className="tk-status">
              <span className="pill ok">
                <i className="dot" aria-hidden="true" />
                Зачислено
              </span>
              {topup.source === 'RECONCILIATION' && (
                <span className="pill rec">
                  <i className="dot" aria-hidden="true" />
                  Восстановлено сверкой
                </span>
              )}
            </span>
          )}
          {topup.status === 'FAILED' && (
            <span className="pill bad">
              <i className="dot" aria-hidden="true" />
              Не прошло
            </span>
          )}
          <span className="mut tk-meta">
            Платёж №{topup.id} · {method} · {formatEventTime(topup.created_at)}
          </span>
        </div>

        <div className="tk-amt">
          <b className={topup.status === 'FAILED' ? 'num' : 'pos num'}>
            {topup.status === 'FAILED'
              ? formatMoney(topup.amount_minor)
              : `+ ${formatMoney(topup.amount_minor)}`}
          </b>
          <span role="status" aria-live="polite">
            {statusSummary}
          </span>
        </div>

        <div className="cut" aria-hidden="true" />

        <div className="stepsV">
          {stages.map((stage, index) => (
            <div key={stage.key} className={stageClassName(stage.state)}>
              <i aria-hidden="true">
                {stage.state === 'done' ? '✓' : stage.state === 'failed' ? '×' : String(index + 1)}
              </i>
              <b>{stage.title}</b>
              <span className={stage.key === 'confirm' ? undefined : 'num'}>{stage.detail}</span>
            </div>
          ))}
        </div>

        {isProcessing && (
          <div className="lead">
            <Icon name="sync" />
            <div>
              <b>Если подтверждение задержится</b>
              мы сверимся с оператором и зачислим сумму сами. Повторно платить не нужно, страница
              обновится сама.
            </div>
          </div>
        )}
        {topup.status === 'CREDITED' && topup.source === 'RECONCILIATION' && (
          <div className="lead rec">
            <Icon name="sync" />
            <div>
              <b>Восстановлено сверкой</b>
              Вебхук оператора не получен — магазин сверился с оператором и зачислил сумму сам
              {topup.reconciliation_run_id !== null
                ? ` (цикл сверки №${topup.reconciliation_run_id})`
                : ''}
              . Повторно платить не нужно.
            </div>
          </div>
        )}
        {topup.status === 'FAILED' && (
          <div className="lead">
            <Icon name="sync" />
            <div>
              <b>Платёж не прошёл</b>
              Баланс не изменился. Если оператор всё же подтвердит платёж позже, магазин зачислит
              сумму сам после сверки — повторно платить не нужно.
            </div>
          </div>
        )}

        {error !== null && (
          <div className="err" role="alert">
            <b>Не удалось обновить статус</b>
            {error.message}
          </div>
        )}

        <div className="acts">
          <Link className="btn pri" to="/">
            Вернуться в магазин
          </Link>
          {topup.status !== 'CREDITED' && (
            <button
              type="button"
              className="btn sec"
              disabled={checking}
              aria-busy={checking}
              onClick={() => {
                void refresh();
              }}
            >
              {checking ? (
                <>
                  <span className="spinner" aria-hidden="true" />
                  Проверяем…
                </>
              ) : (
                'Проверить сейчас'
              )}
            </button>
          )}
        </div>
        {checkTimedOut && isProcessing && (
          <p className="check-note" role="status">
            Оператор ещё не подтвердил — проверим автоматически
          </p>
        )}
      </section>
    </main>
  );
}
