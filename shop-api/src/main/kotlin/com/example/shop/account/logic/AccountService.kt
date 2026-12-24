package com.example.shop.account.logic

import com.example.shop.account.infrastructure.AccountRepository
import com.example.shop.account.infrastructure.AccountRow
import com.example.shop.account.infrastructure.CustomerRow
import com.example.shop.shared.CustomerNotFound
import com.example.shop.shared.Outcome
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Покупатель и баланс: списки демо-покупателей и чтение баланса.
 * Методы только читают по одному запросу; одна бизнес-операция — одна транзакция.
 */
@Service
internal class AccountService(private val repository: AccountRepository) {

    /** Список демо-покупателей для переключателя в шапке. */
    @Transactional(readOnly = true)
    fun listCustomers(): List<CustomerView> = repository.listCustomers().map { it.toView() }

    /** Баланс покупателя или ожидаемая ошибка `CUSTOMER_NOT_FOUND`. */
    @Transactional(readOnly = true)
    fun findAccount(customerId: String): Outcome<AccountView> {
        val row = repository.findAccount(customerId)
            ?: return Outcome.Err(CustomerNotFound(customerId))
        return Outcome.Ok(row.toView())
    }
}

/** Явное преобразование модели хранения в модель логики. */
private fun CustomerRow.toView(): CustomerView = CustomerView(id = id, name = name, initials = initials)

/** Явное преобразование модели хранения в модель логики. */
private fun AccountRow.toView(): AccountView = AccountView(
    customer = customer.toView(),
    availableMinor = availableMinor,
    pendingMinor = pendingMinor,
)
