// Шаг 2 «Оплата» (SPEC §5, AC-01): подтверждение суммы и способа, создание пополнения
// с Idempotency-Key и подтверждение кошелька у оператора.

import { useRef, useState } from 'react';
import { useNavigate } from 'react-router';
import { ApiError } from '../../api/client';
import type { PaymentMethod, Topup } from '../../api/types';
import { createIdempotencyKey } from '../../features/topup/topupForm';
import { paymentMethodLabel } from '../../lib/display';
import { formatMoney } from '../../lib/money';
import { useCustomer } from '../../state/customer-context';

type PayStepProps = {
  amountMinor: number;
  method: PaymentMethod;
  onBack: () => void;
};

type PayError = {
  title: string;
  text: string;
};

function describePayError(caught: unknown): PayError {
  if (caught instanceof ApiError) {
    if (caught.code === 'OPERATOR_UNAVAILABLE') {
      return {
        title: 'Платёжный оператор недоступен',
        text: 'Пополнение создано, но оператор не ответил. Повторите оплату — повтор с тем же ключом не создаст второе пополнение и не спишет деньги дважды.',
      };
    }
    if (caught.code === 'NETWORK') {
      return {
        title: 'Сервис недоступен',
        text: 'Проверьте соединение и повторите оплату. Повтор безопасен: второе пополнение не создастся.',
      };
    }
    return { title: 'Не удалось провести оплату', text: caught.message };
  }
  return {
    title: 'Не удалось провести оплату',
    text: 'Попробуйте ещё раз. Повтор безопасен: второе пополнение не создастся.',
  };
}

export function PayStep({ amountMinor, method, onBack }: PayStepProps) {
  const { api, refreshAccount } = useCustomer();
  const navigate = useNavigate();
  const idempotencyKeyRef = useRef<string | null>(null);
  const createdTopupRef = useRef<Topup | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<PayError | null>(null);

  const idempotencyKey = (): string => {
    if (idempotencyKeyRef.current === null) {
      idempotencyKeyRef.current = createIdempotencyKey();
    }
    return idempotencyKeyRef.current;
  };

  const handlePay = async () => {
    setSubmitting(true);
    setError(null);
    try {
      let topup = createdTopupRef.current;
      if (topup === null) {
        topup = await api.createTopup(
          { amount_minor: amountMinor, method },
          idempotencyKey(),
        );
        createdTopupRef.current = topup;
      }
      const confirmed = await api.confirmTopup(topup.id);
      void refreshAccount();
      navigate(`/balance/top-up/${confirmed.id}`);
    } catch (caught) {
      if (caught instanceof ApiError && caught.status === 409 && createdTopupRef.current !== null) {
        // Пополнение уже завершено: показываем его «билет».
        navigate(`/balance/top-up/${createdTopupRef.current.id}`);
        return;
      }
      setError(describePayError(caught));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <section className="card">
      <div className="chead">
        <h2>Оплата</h2>
        <span className="mut">Шаг 2 из 3</span>
      </div>
      <p className="mut mt">
        Проверьте сумму и способ. В демо оплата подтверждается сразу, без реального списания.
      </p>
      <div className="preview pay-summary">
        <div className="k">Сумма пополнения</div>
        <div className="v num">{formatMoney(amountMinor)}</div>
        <div className="lbl">
          <span>Способ оплаты</span>
          <span>{paymentMethodLabel(method)}</span>
        </div>
      </div>
      {error !== null && (
        <div className="err" role="alert">
          <b>{error.title}</b>
          {error.text}
        </div>
      )}
      <div className="acts">
        <button
          type="button"
          className="btn pri"
          disabled={submitting}
          onClick={() => {
            void handlePay();
          }}
        >
          {submitting ? 'Оплачиваем…' : `Оплатить · ${formatMoney(amountMinor)}`}
        </button>
        <button type="button" className="btn sec" disabled={submitting} onClick={onBack}>
          Назад
        </button>
      </div>
    </section>
  );
}
