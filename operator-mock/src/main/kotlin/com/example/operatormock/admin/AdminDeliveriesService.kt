package com.example.operatormock.admin

import com.example.operatormock.dispatch.FaultState
import com.example.operatormock.dispatch.WebhookDispatcher
import com.example.operatormock.dispatch.infrastructure.DeliveryRepository
import com.example.operatormock.dispatch.infrastructure.DeliveryRow
import com.example.operatormock.dispatch.infrastructure.DeliveryStatus
import com.example.operatormock.shared.ApiException
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service

/** Просмотр очереди доставок и FLUSH накопленных доставок (architecture.md, §9). */
@Service
class AdminDeliveriesService(
    private val repository: DeliveryRepository,
    private val faultState: FaultState,
    private val dispatcher: WebhookDispatcher,
) {

    private val log = LoggerFactory.getLogger(AdminDeliveriesService::class.java)

    fun list(rawStatus: String?, rawLimit: Int?, rawOffset: Int?): DeliveriesPage {
        val status = rawStatus?.takeIf { it.isNotBlank() }?.let(::parseStatus)
        val limit = (rawLimit ?: DEFAULT_LIMIT).coerceIn(MIN_LIMIT, MAX_LIMIT)
        val offset = (rawOffset ?: 0).coerceAtLeast(0)
        val rows = repository.findPage(status, limit + 1, offset)
        val hasMore = rows.size > limit
        return DeliveriesPage(
            items = rows.take(limit).map(::toResource),
            nextOffset = if (hasMore) offset + limit else null,
        )
    }

    /** Делает все QUEUED-доставки созревшими, снимает hold_delivery и будит диспетчер. */
    fun flush(): FlushResource {
        // Сначала делаем очередь созревшей, пока hold ещё действует, и только потом
        // снимаем удержание: опрос не должен забрать половину партии до обновления.
        val released = repository.makeQueuedDue(Instant.now())
        val settings = faultState.releaseHold()
        dispatcher.wakeUp()
        log.atInfo()
            .addKeyValue("released", released)
            .log("Очередь доставок выпущена администратором")
        return FlushResource(released = released, holdDelivery = settings.holdDelivery)
    }

    private fun parseStatus(raw: String): DeliveryStatus {
        val normalized = raw.uppercase()
        return DeliveryStatus.entries.firstOrNull { it.name == normalized } ?: throw ApiException(
            status = HttpStatus.BAD_REQUEST,
            code = "INVALID_REQUEST",
            message = "Неизвестный статус доставки",
            details = mapOf(
                "status" to raw,
                "allowed" to DeliveryStatus.entries.joinToString(",") { it.name },
            ),
        )
    }

    private fun toResource(row: DeliveryRow) = DeliveryResource(
        id = row.id.toString(),
        eventId = row.eventId.toString(),
        operationId = row.operationId.toString(),
        reference = row.reference,
        eventType = row.eventType,
        payload = row.payload,
        attempts = row.attempts,
        status = row.status.name,
        nextAttemptAt = row.nextAttemptAt,
        createdAt = row.createdAt,
        updatedAt = row.updatedAt,
    )

    private companion object {
        const val DEFAULT_LIMIT = 100
        const val MIN_LIMIT = 1
        const val MAX_LIMIT = 500
    }
}
