package com.example.operatormock.payments

import com.example.operatormock.payments.infrastructure.PaymentRow

/** Итог подтверждения платежа покупателем. */
sealed interface ConfirmOutcome {

    /** Платёж найден: переход PENDING → AUTHORIZED выполнен сейчас или был выполнен ранее. */
    data class Operation(val payment: PaymentRow) : ConfirmOutcome

    /** Операции с такой ссылкой нет. */
    data object NotFound : ConfirmOutcome

    /** Платёж уже завершился отказом — подтверждение невозможно. */
    data object Failed : ConfirmOutcome
}
