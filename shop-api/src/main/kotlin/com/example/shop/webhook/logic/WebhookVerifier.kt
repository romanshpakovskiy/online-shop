package com.example.shop.webhook.logic

import com.example.shop.shared.OperatorProperties
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.springframework.stereotype.Component

/**
 * Проверка подписи вебхука (docs/architecture.md, §7):
 * `X-Operator-Signature: t=<unix-сек>, v1=hex(HMAC-SHA256(secret, t + "." + тело))`.
 * Сравнение — постоянного времени; окно защиты от повтора не проверяется:
 * повтор идемпотентен по `event_id` и условию зачисления (docs/DECISIONS.md).
 */
@Component
internal class WebhookVerifier(private val properties: OperatorProperties) {

    private val secret: ByteArray = properties.webhook.secret.toByteArray(StandardCharsets.UTF_8)

    /** true, если заголовок разобран и HMAC по сырому телу совпал. */
    fun isValid(signatureHeader: String?, body: ByteArray): Boolean {
        val (timestamp, providedHex) = parseHeader(signatureHeader) ?: return false
        val expectedHex = hmacHex(timestamp, body)
        return MessageDigest.isEqual(
            providedHex.toByteArray(StandardCharsets.US_ASCII),
            expectedHex.toByteArray(StandardCharsets.US_ASCII),
        )
    }

    private fun parseHeader(header: String?): Pair<String, String>? {
        val parts = header?.takeIf { it.isNotBlank() }?.split(',')?.map { it.trim() } ?: return null
        val timestamp = parts.firstOrNull { it.startsWith("t=") }?.removePrefix("t=")?.trim()
        val signature = parts.firstOrNull { it.startsWith("v1=") }
            ?.removePrefix("v1=")
            ?.trim()
            ?.lowercase(Locale.ROOT)
        return if (timestamp != null && signature != null && isFormatted(timestamp, signature)) {
            timestamp to signature
        } else {
            null
        }
    }

    private fun isFormatted(timestamp: String, signature: String): Boolean =
        TIMESTAMP_FORMAT.matches(timestamp) && SIGNATURE_FORMAT.matches(signature)

    private fun hmacHex(timestamp: String, body: ByteArray): String {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(secret, HMAC_SHA256))
        val prefix = "$timestamp.".toByteArray(StandardCharsets.UTF_8)
        mac.update(prefix)
        mac.update(body)
        return mac.doFinal().joinToString(separator = "") { byte -> String.format(Locale.ROOT, "%02x", byte) }
    }

    private companion object {
        const val HMAC_SHA256 = "HmacSHA256"
        val TIMESTAMP_FORMAT = Regex("^\\d+$")
        val SIGNATURE_FORMAT = Regex("^[0-9a-fA-F]{64}$")
    }
}
