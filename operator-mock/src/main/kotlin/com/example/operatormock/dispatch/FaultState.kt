package com.example.operatormock.dispatch

import java.util.concurrent.atomic.AtomicReference
import org.springframework.stereotype.Component

/**
 * Режимы сбоев мока (architecture.md, §9; ADR-0005). Хранятся в памяти и
 * действуют до перезапуска мока. По умолчанию выключены; меняются частично
 * через PUT /admin/faults. null у задержки означает «использовать штатную
 * настройку» (operator.payments.confirm-delay / без задержки вебхука).
 */
data class FaultSettings(
    val confirmDelayMs: Long? = null,
    val webhookDelayMs: Long? = null,
    val webhookDrop: Boolean = false,
    val webhookDuplicate: Boolean = false,
    val holdDelivery: Boolean = false,
)

/** Значение поля частичного обновления: поле отсутствует или присутствует с новым значением. */
sealed interface PatchField<out T> {
    data object Absent : PatchField<Nothing>

    data class Present<T>(val value: T) : PatchField<T>
}

/** Частичное обновление режимов сбоев; отсутствующие поля не меняются. */
data class FaultsPatch(
    val confirmDelayMs: PatchField<Long?> = PatchField.Absent,
    val webhookDelayMs: PatchField<Long?> = PatchField.Absent,
    val webhookDrop: PatchField<Boolean> = PatchField.Absent,
    val webhookDuplicate: PatchField<Boolean> = PatchField.Absent,
    val holdDelivery: PatchField<Boolean> = PatchField.Absent,
)

@Component
class FaultState {

    private val settings = AtomicReference(FaultSettings())

    fun snapshot(): FaultSettings = settings.get()

    /** Применяет частичное обновление атомарно и возвращает новое состояние. */
    @Synchronized
    fun apply(patch: FaultsPatch): FaultSettings {
        val current = settings.get()
        val updated = current.copy(
            confirmDelayMs = patch.confirmDelayMs.applyTo(current.confirmDelayMs),
            webhookDelayMs = patch.webhookDelayMs.applyTo(current.webhookDelayMs),
            webhookDrop = patch.webhookDrop.applyTo(current.webhookDrop),
            webhookDuplicate = patch.webhookDuplicate.applyTo(current.webhookDuplicate),
            holdDelivery = patch.holdDelivery.applyTo(current.holdDelivery),
        )
        settings.set(updated)
        return updated
    }

    /** Снять удержание очереди (FLUSH) и вернуть новое состояние. */
    @Synchronized
    fun releaseHold(): FaultSettings {
        val updated = settings.get().copy(holdDelivery = false)
        settings.set(updated)
        return updated
    }

    private fun <T> PatchField<T>.applyTo(current: T): T = when (this) {
        PatchField.Absent -> current
        is PatchField.Present -> value
    }
}
