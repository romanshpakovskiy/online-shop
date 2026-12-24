package com.example.shop

import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.SpringBootApplication
import kotlin.test.assertNotNull

class ShopApiApplicationTest {

    @Test
    fun `application is annotated as a Spring Boot application`() {
        assertNotNull(ShopApiApplication::class.java.getAnnotation(SpringBootApplication::class.java))
    }
}
