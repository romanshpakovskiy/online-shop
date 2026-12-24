// Пополнение баланса: шаги 1–2 на /balance/top-up и «билет» шага 3 на /balance/top-up/:id.

import { useEffect, useState } from 'react';
import { useParams, useSearchParams } from 'react-router';
import type { PaymentMethod } from '../../api/types';
import {
  TOPUP_STEPS,
  amountError,
  minorToInput,
  parseAmountInput,
  parsePrefillAmount,
} from '../../features/topup/topupForm';
import { Steps } from '../../layout/Steps';
import { AmountStep } from './AmountStep';
import { PayStep } from './PayStep';
import { TicketStep } from './TicketStep';

export function TopupPage() {
  const { id } = useParams<{ id: string }>();
  if (id !== undefined) {
    return <TicketStep key={id} topupId={id} />;
  }
  return <TopupFlow />;
}

function TopupFlow() {
  const [searchParams] = useSearchParams();
  const prefillRaw = searchParams.get('amount');
  const [amountText, setAmountText] = useState(() => {
    const prefill = parsePrefillAmount(prefillRaw);
    return prefill === null ? '50' : minorToInput(prefill);
  });
  const [method, setMethod] = useState<PaymentMethod>('APPLE_PAY');
  const [step, setStep] = useState<'amount' | 'pay'>('amount');

  useEffect(() => {
    const prefill = parsePrefillAmount(prefillRaw);
    if (prefill !== null) {
      setAmountText(minorToInput(prefill));
      setStep('amount');
    }
  }, [prefillRaw]);

  const parsedMinor = parseAmountInput(amountText);
  const amountMinor = amountError(amountText, parsedMinor) === null ? parsedMinor : null;

  return (
    <main className="body">
      <Steps items={[...TOPUP_STEPS]} current={step === 'amount' ? 0 : 1} />
      {step === 'amount' || amountMinor === null ? (
        <AmountStep
          amountText={amountText}
          onAmountChange={setAmountText}
          method={method}
          onMethodChange={setMethod}
          onNext={() => {
            if (amountMinor !== null) {
              setStep('pay');
            }
          }}
        />
      ) : (
        <PayStep
          amountMinor={amountMinor}
          method={method}
          onBack={() => {
            setStep('amount');
          }}
        />
      )}
    </main>
  );
}
