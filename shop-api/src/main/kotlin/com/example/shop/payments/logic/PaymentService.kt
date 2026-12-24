package com.example.shop.payments.logic

import com.example.shop.orders.infrastructure.OrderRepository
import com.example.shop.orders.infrastructure.OrderRow
import com.example.shop.orders.infrastructure.toView
import com.example.shop.orders.logic.OrderStatus
import com.example.shop.payments.infrastructure.PaymentRepository
import com.example.shop.payments.infrastructure.PaymentRow
import com.example.shop.shared.InsufficientFunds
import com.example.shop.shared.OrderAlreadyPaid
import com.example.shop.shared.OrderIdempotencyKeyReused
import com.example.shop.shared.OrderNotFound
import com.example.shop.shared.Outcome
import io.micrometer.core.instrument.MeterRegistry
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionTemplate

/**
 * Оплата заказа с внутреннего баланса (docs/architecture.md, §3.3 и §6, ADR-0002):
 * одна транзакция — условное списание, попытка оплаты, переход заказа NEW → PAID и
 * проводка леджера. Отклонённые попытки сохраняются и попадают в историю.
 */
@Service
internal class PaymentService(
    private val payments: PaymentRepository,
    private val orders: OrderRepository,
    private val transactions: TransactionTemplate,
    private val meterRegistry: MeterRegistry,
) {

    private val log = LoggerFactory.getLogger(PaymentService::class.java)

    /** Оплата заказа идемпотентна по ключу `(customer_id, idempotency_key)`. */
    @Suppress("ReturnCount") // ранний повтор ключа и разбор конфликта читаются как отдельные ветки
    fun pay(customerId: String, rawOrderId: String, idempotencyKey: String): Outcome<PaidOrderResult> {
        val orderId = rawOrderId.trim().toLongOrNull()
            ?: return Outcome.Err(OrderNotFound(rawOrderId))
        val existing = payments.findByIdempotencyKey(customerId, idempotencyKey)
        if (existing != null) {
            return resolveExisting(existing, orderId)
        }
        return executePayment(customerId, orderId, rawOrderId, idempotencyKey)
    }

    @Suppress("ReturnCount") // конфликт ключа и гонка того же ключа разбираются после отката
    private fun executePayment(
        customerId: String,
        orderId: Long,
        rawOrderId: String,
        idempotencyKey: String,
    ): Outcome<PaidOrderResult> {
        val outcome = try {
            transactions.execute { tx ->
                val order = orders.findByIdAndCustomer(orderId, customerId)
                    ?: return@execute Outcome.Err(OrderNotFound(rawOrderId))
                if (order.status == OrderStatus.PAID) {
                    return@execute Outcome.Err(OrderAlreadyPaid(order.id.toString()))
                }
                val now = Instant.now()
                val balanceAfter = payments.debitIfSufficient(customerId, order.totalMinor)
                if (balanceAfter == null) {
                    decline(tx, customerId, order, idempotencyKey, now)
                } else {
                    complete(tx, customerId, order, idempotencyKey, balanceAfter, now)
                }
            }
        } catch (exception: DataIntegrityViolationException) {
            return resolveIntegrityConflict(customerId, orderId, rawOrderId, idempotencyKey, exception)
        }
        if (outcome is Outcome.Err && outcome.error is OrderAlreadyPaid) {
            // Гонка с тем же ключом: пока эта транзакция ждала счёт, первая уже оплатила
            // заказ. Возвращаем сохранённый результат, а не «уже оплачен».
            val replay = payments.findByIdempotencyKey(customerId, idempotencyKey)
            if (replay != null) {
                return resolveExisting(replay, orderId)
            }
        }
        return outcome
    }

    /**
     * Списание не прошло. Перепроверяем статус заказа: пока запрос ждал блокировку счёта,
     * тот же заказ мог быть оплачен другим ключом. Иначе сохраняем отказ DECLINED и
     * возвращаем недостающую сумму — `total − available`, без сумм в обработке.
     */
    private fun decline(
        tx: TransactionStatus,
        customerId: String,
        order: OrderRow,
        idempotencyKey: String,
        now: Instant,
    ): Outcome<PaidOrderResult> {
        val current = orders.findByIdAndCustomer(order.id, customerId)
        if (current?.status == OrderStatus.PAID) {
            tx.setRollbackOnly()
            return Outcome.Err(OrderAlreadyPaid(order.id.toString()))
        }
        payments.insertPayment(
            orderId = order.id,
            customerId = customerId,
            idempotencyKey = idempotencyKey,
            amountMinor = order.totalMinor,
            status = PaymentStatus.DECLINED,
            createdAt = now,
        )
        val available = payments.currentBalance(customerId) ?: 0L
        val missing = (order.totalMinor - available).coerceAtLeast(0L)
        meterRegistry.counter(METRICS_DECLINED_TOTAL).increment()
        log.atWarn()
            .addKeyValue("order_id", order.id)
            .addKeyValue("customer_id", customerId)
            .addKeyValue("missing_minor", missing)
            .addKeyValue("available_minor", available)
            .log("Оплата заказа отклонена: недостаточно средств")
        return Outcome.Err(
            InsufficientFunds(
                orderId = order.id.toString(),
                missingMinor = missing,
                availableMinor = available,
                totalMinor = order.totalMinor,
            ),
        )
    }

    /** Успех: заказ PAID, попытка SUCCEEDED, проводка леджера с остатком из `RETURNING`. */
    @Suppress("LongParameterList") // контекст оплаты передаётся явно в одну транзакцию
    private fun complete(
        tx: TransactionStatus,
        customerId: String,
        order: OrderRow,
        idempotencyKey: String,
        balanceAfter: Long,
        now: Instant,
    ): Outcome<PaidOrderResult> {
        val paidOrder = orders.markPaidIfNew(order.id, customerId, now)
        if (paidOrder == null) {
            tx.setRollbackOnly()
            return Outcome.Err(OrderAlreadyPaid(order.id.toString()))
        }
        val paymentId = payments.insertPayment(
            orderId = order.id,
            customerId = customerId,
            idempotencyKey = idempotencyKey,
            amountMinor = order.totalMinor,
            status = PaymentStatus.SUCCEEDED,
            createdAt = now,
        )
        payments.insertLedgerEntry(
            customerId = customerId,
            paymentId = paymentId,
            amountMinor = -order.totalMinor,
            balanceAfterMinor = balanceAfter,
            at = now,
        )
        log.atInfo()
            .addKeyValue("order_id", order.id)
            .addKeyValue("payment_id", paymentId)
            .addKeyValue("customer_id", customerId)
            .addKeyValue("amount_minor", order.totalMinor)
            .addKeyValue("balance_after_minor", balanceAfter)
            .log("Заказ оплачен с внутреннего баланса")
        return Outcome.Ok(PaidOrderResult(paidOrder.toView(), created = true))
    }

    /** Повтор ключа: возвращает сохранённый результат, не создавая вторую попытку. */
    private fun resolveExisting(payment: PaymentRow, requestedOrderId: Long): Outcome<PaidOrderResult> {
        if (payment.orderId != requestedOrderId) {
            log.atWarn()
                .addKeyValue("order_id", requestedOrderId)
                .addKeyValue("customer_id", payment.customerId)
                .log("Ключ идемпотентности оплаты повторно использован для другого заказа")
            return Outcome.Err(OrderIdempotencyKeyReused)
        }
        return when (payment.status) {
            PaymentStatus.SUCCEEDED -> succeededReplay(payment)
            PaymentStatus.DECLINED -> declinedReplay(payment)
        }
    }

    private fun succeededReplay(payment: PaymentRow): Outcome<PaidOrderResult> {
        val order = orders.findByIdAndCustomer(payment.orderId, payment.customerId)
            ?: return Outcome.Err(OrderNotFound(payment.orderId.toString()))
        log.atInfo()
            .addKeyValue("order_id", payment.orderId)
            .addKeyValue("payment_id", payment.id)
            .addKeyValue("customer_id", payment.customerId)
            .log("Повтор оплаты по ключу идемпотентности: результат сохранён")
        return Outcome.Ok(PaidOrderResult(order.toView(), created = false))
    }

    private fun declinedReplay(payment: PaymentRow): Outcome<PaidOrderResult> {
        val available = payments.currentBalance(payment.customerId) ?: 0L
        val missing = (payment.amountMinor - available).coerceAtLeast(0L)
        log.atInfo()
            .addKeyValue("order_id", payment.orderId)
            .addKeyValue("payment_id", payment.id)
            .addKeyValue("customer_id", payment.customerId)
            .log("Повтор отклонённой оплаты по ключу идемпотентности")
        return Outcome.Err(
            InsufficientFunds(
                orderId = payment.orderId.toString(),
                missingMinor = missing,
                availableMinor = available,
                totalMinor = payment.amountMinor,
            ),
        )
    }

    /**
     * Гонки ключа идемпотентности и повторной оплаты заказа ловит ограничения базы;
     * транзакция уже откачена. Возвращаем сохранённый результат или `ORDER_ALREADY_PAID`,
     * а неожиданное нарушение пробрасываем дальше.
     */
    @Suppress("ReturnCount") // три исхода гонки: повтор ключа, уже оплачен, неожиданная ошибка
    private fun resolveIntegrityConflict(
        customerId: String,
        orderId: Long,
        rawOrderId: String,
        idempotencyKey: String,
        exception: DataIntegrityViolationException,
    ): Outcome<PaidOrderResult> {
        val existing = payments.findByIdempotencyKey(customerId, idempotencyKey)
        if (existing != null) {
            return resolveExisting(existing, orderId)
        }
        val order = orders.findByIdAndCustomer(orderId, customerId)
        if (order == null) {
            return Outcome.Err(OrderNotFound(rawOrderId))
        }
        if (order.status == OrderStatus.PAID) {
            return Outcome.Err(OrderAlreadyPaid(order.id.toString()))
        }
        throw exception
    }

    private companion object {
        const val METRICS_DECLINED_TOTAL = "payments_declined_total"
    }
}
