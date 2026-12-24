package com.example.operatormock.payments.api

import com.example.operatormock.operations.api.OperationResource
import com.example.operatormock.payments.infrastructure.PaymentRow

/** Явное преобразование модели хранения в модель API (AGENTS.md «Доступ к данным»). */
fun PaymentRow.toOperationResource(): OperationResource = OperationResource(
    operationId = id.toString(),
    reference = merchantReference,
    amountMinor = amountMinor,
    method = method,
    status = status.name,
    seq = seq,
    createdAt = createdAt,
    authorizedAt = authorizedAt,
    completedAt = completedAt,
    updatedAt = updatedAt,
)
