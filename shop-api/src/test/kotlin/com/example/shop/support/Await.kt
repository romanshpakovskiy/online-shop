package com.example.shop.support

import java.time.Duration

/**
 * Ожидание асинхронного события воркера в тесте: возвращает первое ненулевое значение
 * check, иначе падает по таймауту с понятным сообщением.
 */
fun <T : Any> awaitUntil(
    message: String = "условие не выполнилось",
    timeout: Duration = Duration.ofSeconds(10),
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
