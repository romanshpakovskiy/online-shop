package com.example.shop.it

import com.example.shop.it.support.awaitUntil
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * NFR-01: всплеск — 1000 пополнений через API магазина, подтверждение, накопление
 * доставок мока и выпуск одной пачкой. Все вебхуки приняты, очередь inbox разобрана
 * не дольше 30 секунд, ни одна операция не потеряна и не задвоена.
 */
internal class BurstIT : IntegrationTestBase() {

    @BeforeEach
    fun createCustomer() {
        insertCustomer("roman", "Роман", "Р")
    }

    @Test
    @DisplayName("NFR-01 — 1000 вебхуков: все приняты, очередь разобрана не дольше 30 секунд, инвариант цел")
    fun `NFR-01 — 1000 вебхуков, все приняты, очередь разобрана не дольше 30 секунд, инвариант цел`() {
        val count = 1000
        operator.putFaults(mapOf("hold_delivery" to true))

        val executor = Executors.newFixedThreadPool(16)
        val creationStarted = System.nanoTime()
        val results = try {
            (1..count).map { index ->
                executor.submit(
                    Callable {
                        val created = shop.createTopup(
                            "roman",
                            "burst-$index-${UUID.randomUUID()}",
                            500,
                            method = "CARD",
                        )
                        check(created.status == 201) {
                            "createTopup #$index: HTTP ${created.status} ${created.body}"
                        }
                        val topupId = created.json().get("id").asString()
                        val confirmed = shop.confirmTopup("roman", topupId)
                        check(confirmed.status == 200) {
                            "confirmTopup #$index: HTTP ${confirmed.status} ${confirmed.body}"
                        }
                        Triple(created.status, confirmed.status, topupId)
                    },
                )
            }.map { future -> future.get(60, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
        val creationMs = Duration.ofNanos(System.nanoTime() - creationStarted).toMillis()
        assertThat(results).hasSize(count)
        assertThat(results.map { it.first }).containsOnly(201)
        assertThat(results.map { it.second }).containsOnly(200)
        assertThat(shopCount("topups")).isEqualTo(count.toLong())

        awaitUntil(
            "мок накопил 1000 доставок в очереди до FLUSH",
            timeout = Duration.ofSeconds(30),
        ) {
            val queued = operatorJdbc.sql(
                "SELECT COUNT(*) FROM deliveries WHERE status = 'QUEUED'",
            ).query(Long::class.java).single()
            queued.takeIf { it == count.toLong() }
        }
        assertThat(shopCount("webhook_events")).isEqualTo(0)

        val flushStarted = System.nanoTime()
        assertThat(operator.flush().status).isEqualTo(200)

        awaitUntil(
            "все 1000 вебхуков приняты в inbox",
            timeout = Duration.ofSeconds(30),
        ) {
            val accepted = shopCount("webhook_events")
            accepted.takeIf { it == count.toLong() }
        }
        val acceptedMs = Duration.ofNanos(System.nanoTime() - flushStarted).toMillis()

        awaitUntil(
            "очередь inbox разобрана: все 1000 пополнений зачислены",
            timeout = Duration.ofSeconds(30),
        ) {
            val credited = shopJdbc.sql(
                "SELECT COUNT(*) FROM topups WHERE status = 'CREDITED'",
            ).query(Long::class.java).single()
            credited.takeIf { it == count.toLong() }
        }
        val drainedMs = Duration.ofNanos(System.nanoTime() - flushStarted).toMillis()

        println(
            "NFR-01 timings: create+confirm 1000 topups=${creationMs}ms, " +
                "accepted=${acceptedMs}ms, drained=${drainedMs}ms",
        )
        assertThat(drainedMs)
            .describedAs("очередь из 1000 вебхуков разобрана не дольше 30 секунд")
            .isLessThanOrEqualTo(30_000)

        assertThat(
            shopJdbc.sql(
                "SELECT COUNT(*) FROM webhook_events WHERE processed_at IS NOT NULL AND result = 'OK'",
            ).query(Long::class.java).single(),
        ).isEqualTo(count.toLong())
        assertThat(shopJdbc.sql(
            "SELECT COUNT(*) FROM topups WHERE status = 'CREDITED' AND source = 'WEBHOOK'",
        ).query(Long::class.java).single()).isEqualTo(count.toLong())
        assertThat(balanceOf("roman")).isEqualTo(500_000)
        assertThat(shopCount("ledger_entries")).isEqualTo(count.toLong())
        assertBalanceInvariant()
    }
}
