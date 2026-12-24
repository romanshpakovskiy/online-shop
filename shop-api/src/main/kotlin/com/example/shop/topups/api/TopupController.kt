package com.example.shop.topups.api

import com.example.shop.account.api.CUSTOMER_ID_HEADER
import com.example.shop.shared.CustomerHeaderRequired
import com.example.shop.shared.IdempotencyKeyRequired
import com.example.shop.shared.InvalidPaymentMethod
import com.example.shop.shared.InvalidRequest
import com.example.shop.shared.MalformedRequestBody
import com.example.shop.shared.Outcome
import com.example.shop.shared.toResponseEntity
import com.example.shop.shared.validateTopupAmount
import com.example.shop.topups.logic.ConfirmService
import com.example.shop.topups.logic.CreateTopupCommand
import com.example.shop.topups.logic.CreateTopupResult
import com.example.shop.topups.logic.RefreshService
import com.example.shop.topups.logic.TopupMethod
import com.example.shop.topups.logic.TopupService
import com.example.shop.topups.logic.TopupView
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

/** Заголовок идемпотентности создания пополнения (docs/architecture.md, §6). */
internal const val IDEMPOTENCY_KEY_HEADER = "Idempotency-Key"

/** Заголовок условного запроса статуса пополнения (docs/architecture.md, §11). */
internal const val IF_NONE_MATCH_HEADER = "If-None-Match"

/**
 * API пополнений (docs/architecture.md, §10): создание с идемпотентностью,
 * подтверждение оплаты и чтение состояния с ETag для опроса «билета».
 */
@RestController
internal class TopupController(
    private val topupService: TopupService,
    private val confirmService: ConfirmService,
    private val refreshService: RefreshService,
) {

    /** `POST /api/topups` + `Idempotency-Key`: 201 новое, 200 повтор ключа, 422 вне $5…$2 000. */
    @PostMapping("/api/topups")
    fun create(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) idempotencyKeyHeader: String?,
        @RequestBody(required = false) request: CreateTopupRequest?,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        val idempotencyKey = idempotencyKeyHeader?.trim().orEmpty()
        return when {
            customerId.isEmpty() -> CustomerHeaderRequired.toResponseEntity()
            idempotencyKey.isEmpty() -> IdempotencyKeyRequired.toResponseEntity()
            else -> when (val command = validateCreateRequest(customerId, idempotencyKey, request)) {
                is Outcome.Err -> command.error.toResponseEntity()
                is Outcome.Ok -> respondCreate(topupService.create(command.value))
            }
        }
    }

    /** `POST /api/topups/{id}/confirm`: 200 с `paid_at`, 409 если завершено, 503 если оператор недоступен. */
    @PostMapping("/api/topups/{id}/confirm")
    fun confirm(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @PathVariable id: String,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = confirmService.confirm(customerId, id)) {
            is Outcome.Ok -> ResponseEntity.ok(outcome.value.toJson())
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
    }

    /**
     * `POST /api/topups/{id}/refresh` — «Проверить сейчас»: ручная проверка у оператора
     * с записью MANUAL в журнал сверки; 200 с текущим пополнением, 404 для чужого и
     * несуществующего, 503 при недоступном операторе.
     */
    @PostMapping("/api/topups/{id}/refresh")
    fun refresh(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @PathVariable id: String,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = refreshService.refresh(customerId, id)) {
            is Outcome.Ok -> ResponseEntity.ok(outcome.value.toJson())
            is Outcome.Err -> outcome.error.toResponseEntity()
        }
    }

    /** `GET /api/topups/{id}`: 200 + ETag, 304 по `If-None-Match`, 404 для чужого и несуществующего. */
    @GetMapping("/api/topups/{id}")
    fun get(
        @RequestHeader(name = CUSTOMER_ID_HEADER, required = false) customerIdHeader: String?,
        @RequestHeader(name = IF_NONE_MATCH_HEADER, required = false) ifNoneMatch: String?,
        @PathVariable id: String,
    ): ResponseEntity<*> {
        val customerId = customerIdHeader?.trim().orEmpty()
        if (customerId.isEmpty()) {
            return CustomerHeaderRequired.toResponseEntity()
        }
        return when (val outcome = topupService.findForCustomer(id, customerId)) {
            is Outcome.Err -> outcome.error.toResponseEntity()
            is Outcome.Ok -> respondTopup(outcome.value, ifNoneMatch)
        }
    }

    private fun respondCreate(outcome: Outcome<CreateTopupResult>): ResponseEntity<*> =
        when (outcome) {
            is Outcome.Ok -> {
                val status = if (outcome.value.created) HttpStatus.CREATED else HttpStatus.OK
                ResponseEntity.status(status).body(outcome.value.topup.toJson())
            }
            is Outcome.Err -> outcome.error.toResponseEntity()
        }

    private fun respondTopup(topup: TopupView, ifNoneMatch: String?): ResponseEntity<*> {
        val etag = etagFor(topup)
        return if (ifNoneMatchMatches(ifNoneMatch, etag)) {
            ResponseEntity.status(HttpStatus.NOT_MODIFIED).header(HttpHeaders.ETAG, etag).build<Any>()
        } else {
            ResponseEntity.ok().header(HttpHeaders.ETAG, etag).body(topup.toJson())
        }
    }

    @Suppress("ReturnCount") // проверки границы запроса читаются как цепочка ранних выходов
    private fun validateCreateRequest(
        customerId: String,
        idempotencyKey: String,
        request: CreateTopupRequest?,
    ): Outcome<CreateTopupCommand> {
        if (request == null) {
            return Outcome.Err(MalformedRequestBody)
        }
        val amountMinor = request.amountMinor ?: return Outcome.Err(InvalidRequest(field = "amount_minor"))
        val validatedAmount = when (val outcome = validateTopupAmount(amountMinor)) {
            is Outcome.Err -> return Outcome.Err(outcome.error)
            is Outcome.Ok -> outcome.value
        }
        val methodRaw = request.method?.trim().orEmpty()
        if (methodRaw.isEmpty()) {
            return Outcome.Err(InvalidRequest(field = "method"))
        }
        val method = TopupMethod.fromWire(methodRaw)
            ?: return Outcome.Err(InvalidPaymentMethod(methodRaw))
        return Outcome.Ok(
            CreateTopupCommand(
                customerId = customerId,
                idempotencyKey = idempotencyKey,
                amountMinor = validatedAmount,
                method = method,
            ),
        )
    }
}

/** ETag состояния пополнения: меняется при любом изменении статуса, источника и времён. */
internal fun etagFor(topup: TopupView): String {
    val version = listOf(
        topup.id,
        topup.status,
        topup.source,
        topup.failureReason,
        topup.reconciliationRunId,
        topup.paidAt,
        topup.creditedAt,
        topup.failedAt,
    ).joinToString(separator = "|")
    val digest = MessageDigest.getInstance("SHA-256").digest(version.toByteArray(StandardCharsets.UTF_8))
    val hex = digest.joinToString(separator = "") { byte -> String.format(Locale.ROOT, "%02x", byte) }
    return "\"$hex\""
}

/** Совпадает ли `If-None-Match` с текущим ETag: точное значение, список или `*`. */
internal fun ifNoneMatchMatches(header: String?, etag: String): Boolean {
    if (header.isNullOrBlank()) {
        return false
    }
    return header.split(',').any { raw ->
        val token = raw.trim()
        token == "*" || token == etag || token.removePrefix("W/") == etag
    }
}
