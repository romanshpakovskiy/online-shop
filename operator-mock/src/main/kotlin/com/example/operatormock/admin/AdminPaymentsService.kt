package com.example.operatormock.admin

import com.example.operatormock.dispatch.DeliveryQueue
import com.example.operatormock.dispatch.WebhookEvent
import com.example.operatormock.dispatch.WebhookEventType
import com.example.operatormock.payments.PaymentStatus
import com.example.operatormock.payments.infrastructure.PaymentRepository
import com.example.operatormock.payments.infrastructure.PaymentRow
import com.example.operatormock.shared.ApiException
import java.time.Instant
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

/**
 * Административные действия над платежом (architecture.md, §9): завершение
 * отказом и повторная доставка события с новым event_id. Переход и постановка
 * события в доставку — одна транзакция.
 */
@Service
class AdminPaymentsService(
    private val repository: PaymentRepository,
    private val deliveryQueue: DeliveryQueue,
    private val transactions: TransactionTemplate,
) {

    private val log = LoggerFactory.getLogger(AdminPaymentsService::class.java)

    /** Завершает активный платёж отказом и ставит payment.failed в доставку. */
    @Suppress("ReturnCount") // таблица состояний читается лучше с ранними выходами
    fun fail(reference: String): PaymentRow {
        repeat(TRANSITION_ATTEMPTS) {
            val now = Instant.now()
            val transitioned = transactions.execute { _ ->
                val updated = repository.failIfActive(reference, now)
                if (updated) {
                    val payment = repository.findByReference(reference)
                        ?: error("Платёж по ссылке $reference исчез во время операции")
                    deliveryQueue.enqueue(eventOf(payment, WebhookEventType.PAYMENT_FAILED, now))
                }
                updated
            } == true
            val payment = repository.findByReference(reference) ?: notFound(reference)
            if (transitioned) {
                log.atInfo()
                    .addKeyValue("reference", reference)
                    .addKeyValue("operation_id", payment.id)
                    .log("Платёж завершён отказом администратором")
                return payment
            }
            when (payment.status) {
                PaymentStatus.FAILED -> return payment
                PaymentStatus.SUCCESS -> conflict(
                    reference,
                    payment.status,
                    "PAYMENT_ALREADY_COMPLETED",
                    "Платёж уже успешно завершён",
                )
                // PENDING или AUTHORIZED: гонка с переходом — следующая попытка повторит UPDATE.
                PaymentStatus.PENDING, PaymentStatus.AUTHORIZED -> Unit
            }
        }
        val payment = repository.findByReference(reference) ?: notFound(reference)
        if (payment.status == PaymentStatus.FAILED) {
            return payment
        }
        conflict(
            reference,
            payment.status,
            "PAYMENT_ALREADY_COMPLETED",
            "Платёж не удалось завершить отказом",
        )
    }

    /** Отправляет событие платежа ещё раз с новым event_id. */
    fun redeliver(reference: String): RedeliveryResource {
        val payment = repository.findByReference(reference) ?: notFound(reference)
        val eventType = when (payment.status) {
            PaymentStatus.SUCCESS -> WebhookEventType.PAYMENT_CONFIRMED
            PaymentStatus.FAILED -> WebhookEventType.PAYMENT_FAILED
            PaymentStatus.PENDING, PaymentStatus.AUTHORIZED -> conflict(
                reference,
                payment.status,
                "PAYMENT_NOT_COMPLETED",
                "Платёж ещё не завершён, повторять нечего",
            )
        }
        val event = eventOf(payment, eventType, payment.completedAt ?: Instant.now())
        transactions.executeWithoutResult { deliveryQueue.enqueue(event) }
        log.atInfo()
            .addKeyValue("reference", reference)
            .addKeyValue("operation_id", payment.id)
            .addKeyValue("event_id", event.eventId)
            .addKeyValue("event_type", event.type.wireName)
            .log("Событие платежа поставлено на повторную доставку")
        return RedeliveryResource(
            eventId = event.eventId.toString(),
            operationId = payment.id.toString(),
            reference = payment.merchantReference,
            eventType = event.type.wireName,
        )
    }

    private fun eventOf(payment: PaymentRow, type: WebhookEventType, occurredAt: Instant) = WebhookEvent(
        eventId = UUID.randomUUID(),
        type = type,
        operationId = payment.id,
        reference = payment.merchantReference,
        amountMinor = payment.amountMinor,
        method = payment.method,
        occurredAt = occurredAt,
    )

    private fun notFound(reference: String): Nothing = throw ApiException(
        status = HttpStatus.NOT_FOUND,
        code = "OPERATION_NOT_FOUND",
        message = "Операция не найдена",
        details = mapOf("reference" to reference),
    )

    private fun conflict(reference: String, status: PaymentStatus, code: String, message: String): Nothing =
        throw ApiException(
            status = HttpStatus.CONFLICT,
            code = code,
            message = message,
            details = mapOf("reference" to reference, "status" to status.name),
        )

    private companion object {
        const val TRANSITION_ATTEMPTS = 2
    }
}
