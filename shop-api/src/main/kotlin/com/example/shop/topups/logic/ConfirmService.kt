package com.example.shop.topups.logic

import com.example.shop.credit.logic.ConfirmOutcome
import com.example.shop.credit.logic.OperatorGateway
import com.example.shop.shared.OperatorUnavailable
import com.example.shop.shared.Outcome
import com.example.shop.shared.TopupAlreadyCompleted
import com.example.shop.shared.TopupNotFound
import com.example.shop.topups.infrastructure.TopupRepository
import com.example.shop.topups.infrastructure.TopupRow
import com.example.shop.topups.infrastructure.toView
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Шаг «Оплата»: подтверждение кошелька у оператора и запись времени оплаты
 * (docs/architecture.md, §3.1 и §4). Внешний вызов — вне транзакции; повтор
 * идемпотентен, уже завершённое пополнение — 409.
 */
@Service
internal class ConfirmService(
    private val repository: TopupRepository,
    private val gateway: OperatorGateway,
) {

    private val log = LoggerFactory.getLogger(ConfirmService::class.java)

    fun confirm(customerId: String, rawId: String): Outcome<TopupView> {
        val id = rawId.trim().toLongOrNull()
        val row = id?.let { repository.findByIdAndCustomer(it, customerId) }
        return when {
            id == null || row == null -> Outcome.Err(TopupNotFound(rawId))
            row.status != TopupStatus.PROCESSING -> Outcome.Err(TopupAlreadyCompleted(row.status.name))
            else -> callOperator(row)
        }
    }

    private fun callOperator(row: TopupRow): Outcome<TopupView> =
        when (val outcome = gateway.confirm(row.id.toString())) {
            is ConfirmOutcome.Confirmed -> storePaidAt(row, outcome.authorizedAt ?: Instant.now())
            ConfirmOutcome.NotFound -> markFailed(row, TopupFailureReason.NOT_FOUND, "оператор не знает платёж")
            ConfirmOutcome.PaymentFailed -> markFailed(row, TopupFailureReason.DECLINED, "оператор сообщил отказ")
            ConfirmOutcome.Unavailable -> {
                log.atWarn()
                    .addKeyValue("topup_id", row.id)
                    .addKeyValue("customer_id", row.customerId)
                    .log("Оператор недоступен при подтверждении пополнения")
                Outcome.Err(OperatorUnavailable)
            }
        }

    private fun storePaidAt(row: TopupRow, paidAt: Instant): Outcome<TopupView> {
        val updated = repository.updatePaidAtIfProcessing(row.id, paidAt)
        val current = repository.findById(row.id)
        return when {
            current == null -> Outcome.Err(TopupNotFound(row.id.toString()))
            !updated -> Outcome.Err(TopupAlreadyCompleted(current.status.name))
            else -> {
                log.atInfo()
                    .addKeyValue("topup_id", row.id)
                    .addKeyValue("customer_id", row.customerId)
                    .addKeyValue("paid_at", current.paidAt)
                    .log("Оплата пополнения подтверждена у оператора")
                Outcome.Ok(current.toView())
            }
        }
    }

    private fun markFailed(
        row: TopupRow,
        reason: TopupFailureReason,
        explanation: String,
    ): Outcome<TopupView> {
        repository.markFailedIfProcessing(row.id, reason, Instant.now())
        val current = repository.findById(row.id)
        log.atWarn()
            .addKeyValue("topup_id", row.id)
            .addKeyValue("customer_id", row.customerId)
            .addKeyValue("failure_reason", reason.name)
            .log("Подтверждение невозможно: $explanation")
        return Outcome.Err(TopupAlreadyCompleted(current?.status?.name ?: TopupStatus.FAILED.name))
    }
}
