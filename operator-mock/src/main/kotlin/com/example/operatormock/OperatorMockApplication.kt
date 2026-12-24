package com.example.operatormock

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication
@ConfigurationPropertiesScan
class OperatorMockApplication

fun main(args: Array<String>) {
    runApplication<OperatorMockApplication>(args = args)
}
