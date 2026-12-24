package com.example.operatormock.payments

import com.example.operatormock.dispatch.FaultState
import com.example.operatormock.payments.api.RegisterPaymentRequest
import com.example.operatormock.payments.infrastructure.PaymentRepository
import com.example.operatormock.payments.infrastructure.PaymentRow
import com.example.operatormock.shared.ApiException
import java.time.Duration
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service

/**
 * Регистрация платежа со ссылкой магазина и подтверждение покупки.
 * Обе операции идемпотентны: защита — `merchant_reference UNIQUE` и
 * условный UPDATE по статусу (architecture.md, §6 и §9).
 */
@Service
class PaymentService(
    private val repository: PaymentRepository,
    private val properties: PaymentProperties,
    private val faultState: FaultState,
) {

    private val log = LoggerFactory.getLogger(PaymentService::class.java)

    /** Результат регистрации: создан новый платёж или вернулась существующая операция. */
    data class RegisterResult(val payment: PaymentRow, val created: Boolean)

    fun register(request: RegisterPaymentRequest): RegisterResult {
        val reference = requireField(request.reference, "reference")
        val amountMinor = requireAmount(request.amountMinor)
        val method = requireField(request.method, "method")
        val created = repository.insertIfAbsent(reference, amountMinor, method)
        val payment = repository.findByReference(reference)
            ?: error("Платёж по ссылке $reference не найден сразу после регистрации")
        log.atInfo()
            .addKeyValue("reference", reference)
            .addKeyValue("operation_id", payment.id)
            .addKeyValue("created", created)
            .log("Платёж зарегистрирован")
        return RegisterResult(payment, created)
    }

    /**
     * Подтверждение покупки: PENDING → AUTHORIZED и срок доведения сканером.
     * Идемпотентно: AUTHORIZED и SUCCESS возвращают текущее состояние,
     * FAILED — 409 PAYMENT_FAILED.
     */
    @Suppress("ReturnCount") // таблица решений идемпотентности читается лучше с ранними выходами
    fun confirm(reference: String): ConfirmOutcome {
        repeat(CONFIRM_ATTEMPTS) {
            val now = Instant.now()
            val confirmDelay = faultState.snapshot().confirmDelayMs
                ?.let(Duration::ofMillis)
                ?: properties.confirmDelay
            if (repository.authorizeIfPending(reference, now, now.plus(confirmDelay))) {
                val payment = readAfterTransition(reference)
                log.atInfo()
                    .addKeyValue("reference", reference)
                    .addKeyValue("operation_id", payment.id)
                    .addKeyValue("confirm_due_at", payment.confirmDueAt)
                    .log("Платёж подтверждён покупателем")
                return ConfirmOutcome.Operation(payment)
            }
            // Переход не состоялся: платёж уже дальше по циклу, его нет или это гонка
            // с параллельным подтверждением — по состоянию и решаем.
            val payment = repository.findByReference(reference) ?: return ConfirmOutcome.NotFound
            when (payment.status) {
                PaymentStatus.AUTHORIZED, PaymentStatus.SUCCESS -> return ConfirmOutcome.Operation(payment)
                PaymentStatus.FAILED -> return ConfirmOutcome.Failed
                // Статус ещё PENDING: следующая попытка повторит условный UPDATE.
                PaymentStatus.PENDING -> Unit
            }
        }
        // Параллельное подтверждение не разрешилось за попытки — вернуть текущее состояние.
        return ConfirmOutcome.Operation(readAfterTransition(reference))
    }

    private fun readAfterTransition(reference: String): PaymentRow =
        repository.findByReference(reference)
            ?: error("Платёж по ссылке $reference исчез во время операции")

    private fun requireField(raw: String?, name: String): String {
        if (raw.isNullOrBlank()) {
            throw ApiException(
                status = HttpStatus.BAD_REQUEST,
                code = "INVALID_REQUEST",
                message = "Поле $name обязательно",
                details = mapOf(name to "не указано"),
            )
        }
        return raw
    }

    private fun requireAmount(raw: Long?): Long {
        if (raw == null || raw <= 0) {
            throw ApiException(
                status = HttpStatus.BAD_REQUEST,
                code = "INVALID_REQUEST",
                message = "Сумма должна быть положительной",
                details = mapOf("amount_minor" to raw),
            )
        }
        return raw
    }

    private companion object {
        const val CONFIRM_ATTEMPTS = 2
    }
}
