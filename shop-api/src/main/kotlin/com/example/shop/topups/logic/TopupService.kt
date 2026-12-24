package com.example.shop.topups.logic

import com.example.shop.credit.logic.OperatorGateway
import com.example.shop.credit.logic.RegisterOutcome
import com.example.shop.shared.CustomerNotFound
import com.example.shop.shared.IdempotencyKeyReused
import com.example.shop.shared.OperatorUnavailable
import com.example.shop.shared.Outcome
import com.example.shop.shared.TopupNotFound
import com.example.shop.topups.infrastructure.StoredTopup
import com.example.shop.topups.infrastructure.TopupRepository
import com.example.shop.topups.infrastructure.TopupRow
import com.example.shop.topups.infrastructure.toView
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Создание пополнения и чтение его состояния.
 * Запись всегда создаётся до вызова оператора, а ссылкой служит `id` пополнения
 * (docs/architecture.md, §3.1): поэтому повтор запроса после сбоя безопасен.
 * Внешний HTTP-вызов выполняется вне транзакции.
 */
@Service
internal class TopupService(
    private val repository: TopupRepository,
    private val gateway: OperatorGateway,
) {

    private val log = LoggerFactory.getLogger(TopupService::class.java)

    /** Создаёт пополнение идемпотентно по ключу; повтор с тем же ключом возвращает то же пополнение. */
    fun create(command: CreateTopupCommand): Outcome<CreateTopupResult> {
        if (!repository.customerExists(command.customerId)) {
            return Outcome.Err(CustomerNotFound(command.customerId))
        }
        val stored = repository.insertIfAbsent(
            customerId = command.customerId,
            idempotencyKey = command.idempotencyKey,
            amountMinor = command.amountMinor,
            method = command.method,
            now = Instant.now(),
        )
        return when {
            !stored.created && stored.row.mismatches(command) -> {
                log.atWarn()
                    .addKeyValue("topup_id", stored.row.id)
                    .addKeyValue("customer_id", command.customerId)
                    .log("Ключ идемпотентности повторно использован с другими параметрами")
                Outcome.Err(IdempotencyKeyReused)
            }
            stored.row.operatorOperationId != null -> {
                log.atInfo()
                    .addKeyValue("topup_id", stored.row.id)
                    .addKeyValue("customer_id", stored.row.customerId)
                    .addKeyValue("created", false)
                    .log("Повтор запроса пополнения по ключу идемпотентности")
                Outcome.Ok(CreateTopupResult(stored.row.toView(), created = stored.created))
            }
            else -> registerWithOperator(stored)
        }
    }

    /** Пополнение покупателя для опроса статуса; чужое пополнение неотличимо от отсутствующего. */
    fun findForCustomer(rawId: String, customerId: String): Outcome<TopupView> {
        val row = rawId.trim().toLongOrNull()?.let { repository.findByIdAndCustomer(it, customerId) }
        return row?.let { Outcome.Ok(it.toView()) } ?: Outcome.Err(TopupNotFound(rawId))
    }

    private fun registerWithOperator(stored: StoredTopup): Outcome<CreateTopupResult> {
        val row = stored.row
        return when (val outcome = gateway.register(row.id.toString(), row.amountMinor, row.method.name)) {
            is RegisterOutcome.Registered -> {
                repository.updateOperatorOperationId(row.id, outcome.operationId)
                log.atInfo()
                    .addKeyValue("topup_id", row.id)
                    .addKeyValue("customer_id", row.customerId)
                    .addKeyValue("operation_id", outcome.operationId)
                    .addKeyValue("created", stored.created)
                    .log("Пополнение создано и зарегистрировано у оператора")
                Outcome.Ok(
                    CreateTopupResult(
                        topup = row.copy(operatorOperationId = outcome.operationId).toView(),
                        created = stored.created,
                    ),
                )
            }
            RegisterOutcome.Unavailable -> {
                log.atWarn()
                    .addKeyValue("topup_id", row.id)
                    .addKeyValue("customer_id", row.customerId)
                    .log("Оператор недоступен при регистрации пополнения")
                Outcome.Err(OperatorUnavailable)
            }
        }
    }
}

/** Повтор ключа с другой суммой или способом оплаты — конфликт ключа, а не новое пополнение. */
private fun TopupRow.mismatches(command: CreateTopupCommand): Boolean =
    amountMinor != command.amountMinor || method != command.method
