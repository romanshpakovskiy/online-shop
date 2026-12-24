package com.example.operatormock.dispatch

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.springframework.stereotype.Component

/**
 * Подпись вебхука (architecture.md, §7):
 * `X-Operator-Signature: t=<unix-сек>, v1=hex(HMAC-SHA256(secret, t + "." + тело))`.
 */
@Component
class WebhookSigner(private val properties: WebhookProperties) {

    /** Считает значение заголовка для тела в момент отправки. */
    fun sign(body: String, at: Instant): String {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(properties.secret.toByteArray(StandardCharsets.UTF_8), HMAC_SHA256))
        val seconds = at.epochSecond
        val message = "$seconds.$body".toByteArray(StandardCharsets.UTF_8)
        val hex = hexOf(mac.doFinal(message))
        return "t=$seconds, v1=$hex"
    }

    private fun hexOf(bytes: ByteArray): String = bytes.joinToString(separator = "") { byte ->
        String.format(Locale.ROOT, "%02x", byte)
    }

    private companion object {
        const val HMAC_SHA256 = "HmacSHA256"
    }
}
