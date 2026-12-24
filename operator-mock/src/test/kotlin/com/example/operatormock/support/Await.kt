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

private const val POLL_STEP_MILLIS = 25L
