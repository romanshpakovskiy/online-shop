// Шаги пошагового процесса — разметка и классы из мокапа (.steps).
// Пройденные шаги помечаются галочкой, линия до текущего шага закрашивается.

import { Fragment } from 'react';

type StepsProps = {
  items: string[];
  /** Индекс текущего шага, начиная с нуля. */
  current: number;
};

export function Steps({ items, current }: StepsProps) {
  return (
    <div className="steps" aria-label="Шаги">
      {items.map((label, index) => (
        <Fragment key={label}>
          {index > 0 && <span className={index <= current ? 'ln done' : 'ln'} aria-hidden="true" />}
          <span
            className={index < current ? 's done' : index === current ? 's on' : 's'}
            aria-current={index === current ? 'step' : undefined}
          >
            <i aria-hidden="true">{index < current ? '✓' : index + 1}</i>
            <b className="lbl">{label}</b>
          </span>
        </Fragment>
      ))}
    </div>
  );
}
