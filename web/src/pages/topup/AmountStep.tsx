// Шаг 1 «Сумма и способ» (SPEC §5, AC-13): сумма с пресетами, способ оплаты
// и панель «Сейчас на балансе» → «После подтверждения».

import type { ReactNode } from 'react';
import type { PaymentMethod } from '../../api/types';
import {
  AMOUNT_PRESETS_MINOR,
  MAX_TOPUP_MINOR,
  MIN_TOPUP_MINOR,
  amountError,
  minorToInput,
  parseAmountInput,
} from '../../features/topup/topupForm';
import { Icon } from '../../layout/icons';
import { formatMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';

type AmountStepProps = {
  amountText: string;
  onAmountChange: (value: string) => void;
  method: PaymentMethod;
  onMethodChange: (method: PaymentMethod) => void;
  onNext: () => void;
};

const METHOD_OPTIONS: Array<{
  value: PaymentMethod;
  label: string;
  title: ReactNode;
  subtitle: string;
}> = [
  {
    value: 'APPLE_PAY',
    label: 'Apple Pay',
    title: (
      <b className="pay">
        <Icon name="apple" className="apple" />
        Pay
      </b>
    ),
    subtitle: 'iPhone · Face ID',
  },
  {
    value: 'GOOGLE_PAY',
    label: 'Google Pay',
    title: (
      <b className="pay">
        <span className="gg">G</span>Pay
      </b>
    ),
    subtitle: 'Google Аккаунт',
  },
  {
    value: 'CARD',
    label: 'Карта',
    title: (
      <b className="pay">
        <Icon name="card" />
        Карта
      </b>
    ),
    subtitle: '···· 4242',
  },
];

function presetLabel(minor: number): string {
  return `$${minor / 100}`;
}

export function AmountStep({
  amountText,
  onAmountChange,
  method,
  onMethodChange,
  onNext,
}: AmountStepProps) {
  const { account, accountStatus, reload } = useCustomer();
  const amountMinor = parseAmountInput(amountText);
  const error = amountError(amountText, amountMinor);
  const valid = error === null && amountMinor !== null;
  const amountForPreview = valid ? amountMinor : 0;

  const available = account?.available_minor ?? 0;
  const pending = account?.pending_minor ?? 0;
  const projected = available + pending + amountForPreview;
  const barTotal = Math.max(1, projected);
  const availablePercent = (available / barTotal) * 100;
  const pendingPercent = (pending / barTotal) * 100;

  return (
    <section className="card">
      <div className="chead">
        <h2>Пополнение баланса</h2>
        <span className="mut">Шаг 1 из 3</span>
      </div>
      <div className="split2 mt">
        <div>
          <div className="label" id="amount-label">
            Сумма пополнения{' '}
            <span>
              · от {formatMoney(MIN_TOPUP_MINOR)} до {formatMoney(MAX_TOPUP_MINOR)}
            </span>
          </div>
          <div className={error === null ? 'amount' : 'amount err'}>
            <span aria-hidden="true">$</span>
            <input
              className="num"
              type="text"
              inputMode="decimal"
              autoComplete="off"
              aria-labelledby="amount-label"
              aria-invalid={error !== null}
              aria-describedby={error !== null ? 'amount-error' : undefined}
              value={amountText}
              onChange={(event) => {
                onAmountChange(event.target.value);
              }}
            />
          </div>
          {error !== null && (
            <p className="form-err" id="amount-error" role="alert">
              {error}
            </p>
          )}
          <div className="chips">
            {AMOUNT_PRESETS_MINOR.map((preset) => {
              const active = amountMinor === preset;
              return (
                <button
                  key={preset}
                  type="button"
                  className={active ? 'chip on' : 'chip'}
                  aria-pressed={active}
                  onClick={() => {
                    onAmountChange(minorToInput(preset));
                  }}
                >
                  {presetLabel(preset)}
                </button>
              );
            })}
          </div>
          <div className="label mt-lg">Способ оплаты</div>
          <div className="methods" role="radiogroup" aria-label="Способ оплаты">
            {METHOD_OPTIONS.map((option) => {
              const active = method === option.value;
              return (
                <button
                  key={option.value}
                  type="button"
                  role="radio"
                  aria-checked={active}
                  aria-label={option.label}
                  className={active ? 'method on' : 'method'}
                  onClick={() => {
                    onMethodChange(option.value);
                  }}
                >
                  {option.title}
                  <span>{option.subtitle}</span>
                </button>
              );
            })}
          </div>
        </div>

        <div className="preview">
          <div className="k">Сейчас на балансе</div>
          {accountStatus === 'loading' && (
            <>
              <div className="v num" aria-busy="true">
                …
              </div>
              <p className="mut mt">Загружаем баланс…</p>
            </>
          )}
          {accountStatus === 'error' && (
            <>
              <div className="v">Баланс недоступен</div>
              <p className="mut mt">Не удалось загрузить баланс.</p>
              <button
                type="button"
                className="btn sec btn-small"
                onClick={() => {
                  reload();
                }}
              >
                Повторить
              </button>
            </>
          )}
          {accountStatus === 'ready' && account !== null && (
            <>
              <div className="v num">{formatMoney(account.available_minor)}</div>
              <div className="barv" aria-hidden="true">
                <i style={{ width: `${availablePercent}%` }} />
                <em style={{ width: `${pendingPercent}%` }} />
              </div>
              <div className="lbl">
                <span className="num">Доступно {formatMoney(account.available_minor)}</span>
                <span className="num">В обработке {formatMoney(account.pending_minor)}</span>
              </div>
              <div className="to">
                После подтверждения
                <b className="num">{formatMoney(projected)}</b>
                <span>
                  {account.pending_minor > 0
                    ? 'с учётом суммы в обработке'
                    : 'после зачисления пополнения'}
                </span>
              </div>
            </>
          )}
        </div>
      </div>
      <button
        type="button"
        className="btn pri wide"
        disabled={!valid}
        onClick={onNext}
      >
        Перейти к оплате · {formatMoney(valid ? amountMinor : 0)}
      </button>
    </section>
  );
}
