package com.example.shop.support

import java.time.Instant
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Тело вебхука оператора в форме контракта architecture.md, §7. */
@Suppress("LongParameterList") // тело контракта — ровно семь полей; параметры отражают их явно
fun webhookBody(
    eventId: String = UUID.randomUUID().toString(),
    type: String = "payment.confirmed",
    operationId: String = UUID.randomUUID().toString(),
    reference: String,
    amountMinor: Long = 5000,
    method: String = "CARD",
    occurredAt: Instant = Instant.now(),
): String = """
    {"event_id":"$eventId","type":"$type","operation_id":"$operationId","reference":"$reference",
     "amount_minor":$amountMinor,"method":"$method","occurred_at":"$occurredAt"}
""".trimIndent().replace("\n", "")

/** Подпись `X-Operator-Signature: t=<unix-сек>, v1=hex(HMAC-SHA256(secret, t + "." + тело))`. */
fun signWebhook(secret: String, body: String, at: Instant = Instant.now()): String {
    val seconds = at.epochSecond
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    val hex = mac.doFinal("$seconds.$body".toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> String.format(Locale.ROOT, "%02x", byte) }
    return "t=$seconds, v1=$hex"
}
