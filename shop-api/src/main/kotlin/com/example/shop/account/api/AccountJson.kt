package com.example.shop.account.api

import com.example.shop.account.logic.AccountView
import com.example.shop.account.logic.CustomerView

/**
 * Модели ответов API: поля и имена — `web/src/api/types.ts` (`Customer`, `Account`).
 * Идентификаторы — строки (docs/architecture.md, §10); добавлять поля из типов нельзя.
 */
data class CustomerJson(val id: String, val name: String, val initials: String)

/** Ответ `GET /api/account`: покупатель, доступный баланс и сумма в обработке. */
data class AccountJson(
    val customer: CustomerJson,
    val availableMinor: Long,
    val pendingMinor: Long,
)

/** Явное преобразование модели логики в модель API. */
internal fun CustomerView.toJson(): CustomerJson = CustomerJson(id = id, name = name, initials = initials)

/** Явное преобразование модели логики в модель API. */
internal fun AccountView.toJson(): AccountJson = AccountJson(
    customer = customer.toJson(),
    availableMinor = availableMinor,
    pendingMinor = pendingMinor,
)
