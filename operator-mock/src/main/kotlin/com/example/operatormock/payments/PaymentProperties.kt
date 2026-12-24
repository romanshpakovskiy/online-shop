package com.example.operatormock.payments

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/** Настройки жизненного цикла платежей. */
@ConfigurationProperties(prefix = "operator.payments")
data class PaymentProperties(
    /** Сколько после подтверждения покупателя платёж доходит до конечного состояния. */
    val confirmDelay: Duration = DEFAULT_CONFIRM_DELAY,
) {
    init {
        require(!confirmDelay.isNegative) { "operator.payments.confirm-delay не может быть отрицательным" }
    }

    companion object {
        val DEFAULT_CONFIRM_DELAY: Duration = Duration.ofSeconds(3)
    }
}
