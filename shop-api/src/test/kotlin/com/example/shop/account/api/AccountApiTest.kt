package com.example.shop.account.api

import com.example.shop.support.IntegrationTestBase
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** GET /api/account: баланс, сумма в обработке и ошибки выбора покупателя. */
internal class AccountApiTest : IntegrationTestBase() {

    @Test
    fun `баланс и сумма пополнений в обработке возвращаются выбранному покупателю`() {
        insertCustomer(id = "roman", name = "Роман", initials = "Р", balanceMinor = 10_000)
        insertTopup(customerId = "roman", idempotencyKey = "k1", amountMinor = 5_000, status = "PROCESSING")
        insertTopup(customerId = "roman", idempotencyKey = "k2", amountMinor = 7_000, status = "PROCESSING")
        // Зачисленное в available не входит; в обработке только PROCESSING.
        insertTopup(customerId = "roman", idempotencyKey = "k3", amountMinor = 3_000, status = "CREDITED")

        mockMvc.get("/api/account") {
            header("X-Customer-Id", "roman")
        }.andExpect {
            status { isOk() }
            jsonPath("customer.id") { value("roman") }
            jsonPath("customer.name") { value("Роман") }
            jsonPath("customer.initials") { value("Р") }
            jsonPath("available_minor") { value(10_000) }
            jsonPath("pending_minor") { value(12_000) }
        }
    }

    @Test
    fun `запрос без заголовка X-Customer-Id отклоняется с 400 CUSTOMER_HEADER_REQUIRED`() {
        mockMvc.get("/api/account").andExpect {
            status { isBadRequest() }
            jsonPath("code") { value("CUSTOMER_HEADER_REQUIRED") }
            jsonPath("message") { exists() }
        }
    }

    @Test
    fun `неизвестный покупатель — 404 CUSTOMER_NOT_FOUND с деталями`() {
        mockMvc.get("/api/account") {
            header("X-Customer-Id", "nobody")
        }.andExpect {
            status { isNotFound() }
            jsonPath("code") { value("CUSTOMER_NOT_FOUND") }
            jsonPath("details.customer_id") { value("nobody") }
        }
    }

    @Test
    fun `пустой заголовок X-Customer-Id считается отсутствующим`() {
        mockMvc.get("/api/account") {
            header("X-Customer-Id", "   ")
        }.andExpect {
            status { isBadRequest() }
            jsonPath("code") { value("CUSTOMER_HEADER_REQUIRED") }
        }
    }
}
