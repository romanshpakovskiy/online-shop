package com.example.shop.account.logic

/** Покупатель — модель логики: не модель хранения и не модель API. */
data class CustomerView(val id: String, val name: String, val initials: String)

/**
 * Баланс покупателя: доступное (только зачисленное) и сумма пополнений в обработке.
 * `pending_minor` не входит в `available_minor` (docs/architecture.md, §10).
 */
data class AccountView(
    val customer: CustomerView,
    val availableMinor: Long,
    val pendingMinor: Long,
)
