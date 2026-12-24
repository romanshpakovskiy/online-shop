package com.example.operatormock.dispatch

import com.example.operatormock.dispatch.infrastructure.DeliveryRepository
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * Единственная точка постановки события в доставку — расширение для T-06:
 * режимы webhook_delay, webhook_drop, webhook_duplicate и hold_delivery
 * реализуются здесь, не в сканере. Вызывается внутри транзакции перехода
 * платежа, поэтому событие не теряется при падении процесса.
 */
@Component
class DeliveryQueue(
    private val objectMapper: ObjectMapper,
    private val repository: DeliveryRepository,
) {

    /** Готовит JSON-тело и ставит строку доставки в очередь. */
    fun enqueue(event: WebhookEvent) {
        val payload = objectMapper.writeValueAsString(event)
        repository.insert(
            eventId = event.eventId,
            operationId = event.operationId,
            reference = event.reference,
            eventType = event.type.wireName,
            payload = payload,
        )
    }
}
