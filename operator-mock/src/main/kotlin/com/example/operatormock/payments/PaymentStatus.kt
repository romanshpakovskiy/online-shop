package com.example.operatormock.payments

/** Состояния платежа у оператора: PENDING → AUTHORIZED → SUCCESS или FAILED. */
enum class PaymentStatus {
    PENDING,
    AUTHORIZED,
    SUCCESS,
    FAILED,
}
