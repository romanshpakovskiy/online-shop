package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import java.time.Duration
import java.time.OffsetDateTime
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * NFR-06: магазин остановлен, пока мок пытается доставить вебхук. Доставка
 * повторяется с нарастающей паузой и доходит после старта магазина; платёж
 * зачисляется ровно один раз.
 */
internal class ShopOutageIT : IntegrationTestBase() {

    @BeforeEach
    fun createCustomer() {
        insertCustomer("roman", "Роман", "Р")
    }

    @Test
    fun `NFR-06 — пока магазин недоступен, доставки повторяются с нарастающей паузой и доходят после старта`() {
        operator.putFaults(mapOf("hold_delivery" to true))
        val created = shop.createTopup("roman", "outage-key-${System.nanoTime()}", 5000, method = "CARD")
        assertThat(created.status).isEqualTo(201)
        val topupId = created.json().get("id").asString()
        assertThat(shop.confirmTopup("roman", topupId).status).isEqualTo(200)

        awaitUntil("мок провёл платёж и поставил доставку в очередь") {
            val operation = operator.operationByReference(topupId).json().get("status").asString()
            val queued = operatorJdbc.sql(
                "SELECT COUNT(*) FROM deliveries WHERE reference = :ref AND status = 'QUEUED'",
            )
                .param("ref", topupId)
                .query(Long::class.java)
                .single()
            queued.takeIf { operation == "SUCCESS" && it == 1L }
        }

        stopShop()
        val outageStarted = System.nanoTime()
        assertThat(operator.flush().status).isEqualTo(200)

        val firstAttempt = awaitUntil(
            "пока магазин недоступен, мок сделал первую попытку доставки",
            timeout = Duration.ofSeconds(10),
        ) {
            deliveryAttempts(topupId).takeIf { it.attempts >= 1 }
        }
        val pauseAfterFirstMs = Duration.between(firstAttempt.updatedAt, firstAttempt.nextAttemptAt).toMillis()

        val secondAttempt = awaitUntil(
            "пока магазин недоступен, мок повторил доставку минимум дважды",
            timeout = Duration.ofSeconds(10),
        ) {
            deliveryAttempts(topupId).takeIf { it.attempts >= 2 }
        }
        val pauseAfterSecondMs = Duration.between(
            secondAttempt.updatedAt,
            secondAttempt.nextAttemptAt,
        ).toMillis()
        println(
            "NFR-06 timings: attempts=${secondAttempt.attempts}, pause1=${pauseAfterFirstMs}ms, " +
                "pause2=${pauseAfterSecondMs}ms, " +
                "shop down=${Duration.ofNanos(System.nanoTime() - outageStarted).toMillis()}ms",
        )
        assertThat(pauseAfterSecondMs)
            .describedAs("пауза повтора растёт: после 2-й неудачи больше, чем после 1-й")
            .isGreaterThan(pauseAfterFirstMs)
            .isGreaterThanOrEqualTo(150)
        assertThat(balanceOf("roman")).isEqualTo(0)

        val resumeStarted = System.nanoTime()
        resumeShop()
        awaitUntil(
            "после старта магазина доставка доходит и пополнение зачисляется",
            timeout = Duration.ofSeconds(20),
        ) {
            val status = operatorJdbc.sql(
                "SELECT status FROM deliveries WHERE reference = :ref",
            )
                .param("ref", topupId)
                .query(String::class.java)
                .single()
            val topup = topupDb(topupId)
            if (status == "DELIVERED" && topup?.status == "CREDITED") {
                topup
            } else {
                null
            }
        }
        println(
            "NFR-06 timings: resumed and delivered in " +
                "${Duration.ofNanos(System.nanoTime() - resumeStarted).toMillis()}ms",
        )

        val finalAttempts = operatorJdbc.sql(
            "SELECT attempts FROM deliveries WHERE reference = :ref",
        )
            .param("ref", topupId)
            .query(Int::class.java)
            .single()
        assertThat(finalAttempts).isGreaterThanOrEqualTo(2)
        assertThat(balanceOf("roman")).isEqualTo(5000)
        assertThat(shopCount("ledger_entries")).isEqualTo(1)
        assertThat(topupDb(topupId)?.source).isEqualTo("WEBHOOK")
        assertBalanceInvariant()
    }

    private fun deliveryAttempts(topupId: String): AttemptState = operatorJdbc.sql(
        """
        SELECT attempts, updated_at, next_attempt_at
          FROM deliveries
         WHERE reference = :ref
        """.trimIndent(),
    )
        .param("ref", topupId)
        .query { rs, _ ->
            AttemptState(
                attempts = rs.getInt("attempts"),
                updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java).toInstant(),
                nextAttemptAt = rs.getObject("next_attempt_at", OffsetDateTime::class.java).toInstant(),
            )
        }
        .single()

    private data class AttemptState(
        val attempts: Int,
        val updatedAt: java.time.Instant,
        val nextAttemptAt: java.time.Instant,
    )
}
