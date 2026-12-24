package com.example.operatormock

import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.SpringBootApplication
import kotlin.test.assertNotNull

class OperatorMockApplicationTest {

    @Test
    fun `application is annotated as a Spring Boot application`() {
        assertNotNull(OperatorMockApplication::class.java.getAnnotation(SpringBootApplication::class.java))
    }
}
