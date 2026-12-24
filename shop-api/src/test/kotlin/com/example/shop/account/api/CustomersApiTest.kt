package com.example.shop.account.api

import com.example.shop.support.IntegrationTestBase
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** GET /api/customers: список демо-покупателей для переключателя в шапке. */
internal class CustomersApiTest : IntegrationTestBase() {

    @Test
    fun `список демо-покупателей возвращается из базы`() {
        insertCustomer(id = "roman", name = "Роман", initials = "Р")
        insertCustomer(id = "alice", name = "Алиса", initials = "А")

        mockMvc.get("/api/customers").andExpect {
            status { isOk() }
            jsonPath("$[0].id") { value("alice") }
            jsonPath("$[0].name") { value("Алиса") }
            jsonPath("$[0].initials") { value("А") }
            jsonPath("$[1].id") { value("roman") }
            jsonPath("$[1].initials") { value("Р") }
        }
    }
}
