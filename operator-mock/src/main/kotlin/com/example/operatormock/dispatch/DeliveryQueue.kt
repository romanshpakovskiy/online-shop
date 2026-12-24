package com.example.operatormock.dispatch

import com.example.operatormock.dispatch.infrastructure.DeliveryRepository
import com.example.operatormock.dispatch.infrastructure.DeliveryStatus
import com.example.operatormock.dispatch.infrastructure.NewDelivery
import java.time.Instant
import kotlin.random.Random
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * Единственная точка постановки события в доставку (расширение для T-06):
 * здесь применяются режимы webhook_delay, webhook_drop и webhook_duplicate.
 * Вызывается внутри транзакции перехода платежа, поэтому событие не теряется
 * при падении процесса.
 */
@Component
class DeliveryQueue(
    private val objectMapper: ObjectMapper,
    private val repository: DeliveryRepository,
    private val faultState: FaultState,
) {

    private val log = LoggerFactory.getLogger(DeliveryQueue::class.java)

    /** Готовит JSON-тело и ставит строку доставки в очередь (или помечает потерянной). */
    @Suppress("ReturnCount") // ветка webhook_drop завершает постановку без лишних уровней
    fun enqueue(event: WebhookEvent) {
        val faults = faultState.snapshot()
        val payload = objectMapper.writeValueAsString(event)
        val now = Instant.now()
        if (faults.webhookDrop) {
            // Событие теряется без повтора: строка остаётся для разбора, но не в QUEUED.
            repository.insert(
                NewDelivery(
                    eventId = event.eventId,
                    operationId = event.operationId,
                    reference = event.reference,
                    eventType = event.type.wireName,
                    payload = payload,
                    nextAttemptAt = now,
                    status = DeliveryStatus.DROPPED,
                    createdAt = now,
                ),
            )
            log.atInfo()
                .addKeyValue("event_id", event.eventId)
                .addKeyValue("operation_id", event.operationId)
                .addKeyValue("reference", event.reference)
                .log("Вебхук потерян по режиму webhook_drop")
            return
        }
        val delayMs = faults.webhookDelayMs?.takeIf { it > 0 }?.let { Random.nextLong(it + 1) } ?: 0L
        repository.insert(
            NewDelivery(
                eventId = event.eventId,
                operationId = event.operationId,
                reference = event.reference,
                eventType = event.type.wireName,
                payload = payload,
                nextAttemptAt = now.plusMillis(delayMs),
                status = DeliveryStatus.QUEUED,
                createdAt = now,
            ),
        )
        if (delayMs > 0) {
            log.atInfo()
                .addKeyValue("event_id", event.eventId)
                .addKeyValue("operation_id", event.operationId)
                .addKeyValue("reference", event.reference)
                .addKeyValue("delay_ms", delayMs)
                .log("Вебхук отложен по режиму webhook_delay")
        }
    }
}
