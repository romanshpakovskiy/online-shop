package com.example.shop.it.support

import java.time.Duration

/**
 * Ожидание асинхронного события в интеграционном тесте: возвращает первое непустое
 * значение check, иначе падает по таймауту с понятным сообщением. Без фиксированных
 * пауз: опрос условия с коротким шагом до дедлайна.
 */
internal fun <T : Any> awaitUntil(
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
