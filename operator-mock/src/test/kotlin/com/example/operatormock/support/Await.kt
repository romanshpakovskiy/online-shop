package com.example.operatormock.support

import java.time.Duration

/**
 * Ожидание асинхронного события мока (сканер, диспетчер) в интеграционном тесте:
 * возвращает первое непустое значение check, иначе AssertionError по таймауту.
 */
fun <T : Any> awaitUntil(
    message: String = "условие не выполнилось",
    timeout: Duration = Duration.ofSeconds(15),
    check: () -> T?,
): T {
    val deadline = System.nanoTime() + timeout.toNanos()
    while (true) {
        check()?.let { return it }
        if (System.nanoTime() >= deadline) {
            throw AssertionError("Ожидание не удалось за ${timeout.toMillis()} мс: $message")
        }
        Thread.sleep(POLL_STEP_MILLIS)
    }
}

/** Выждать заданный интервал (несколько циклов опроса), чтобы убедиться, что событие не происходит. */
fun awaitFor(duration: Duration) {
    val deadline = System.nanoTime() + duration.toNanos()
    while (true) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) {
            return
        }
        Thread.sleep(minOf(POLL_STEP_MILLIS, remaining / 1_000_000 + 1))
    }
}

private const val POLL_STEP_MILLIS = 25L
