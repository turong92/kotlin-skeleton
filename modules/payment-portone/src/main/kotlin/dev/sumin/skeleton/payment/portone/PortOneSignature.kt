package dev.sumin.skeleton.payment.portone

import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Standard Webhooks 서명 확인(포트원 웹훅 버전 `2024-04-25`).
 * 서명 대상은 `{webhook-id}.{webhook-timestamp}.{원문}`, HMAC-SHA256, 키는 비밀의 `whsec_` 뒤를 base64 로 푼 바이트다. `webhook-signature` 는 공백으로 나뉜 `v1,<base64>` 여럿이고 하나만 맞으면 된다.
 * 시각이 지금과 [tolerance] 보다 멀면(과거 · 미래 모두) 거절한다 - 재전송 공격을 막는다.
 * 출처: https://github.com/standard-webhooks/standard-webhooks/blob/main/spec/standard-webhooks.md
 */
internal object PortOneSignature {
    fun verify(id: String?, timestamp: String?, signatures: String?, body: ByteArray, secret: String, now: Instant, tolerance: Duration): Boolean {
        if (id.isNullOrBlank() || timestamp.isNullOrBlank() || signatures.isNullOrBlank()) return false
        val ts = timestamp.toLongOrNull() ?: return false
        // 달력 밖의 시각은 서명 없는 요청과 같다 - 500 이 아니라 거절
        val sentAt = runCatching { Instant.ofEpochSecond(ts) }.getOrNull() ?: return false
        if (Duration.between(sentAt, now).abs() > tolerance) return false
        val key = keyOf(secret) ?: return false
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        val expected = mac.doFinal("$id.$ts.".toByteArray() + body)
        var matched = false
        // 모든 후보를 끝까지 비교한다 - 몇 번째에서 맞았는지가 시간으로 새지 않게
        for (candidate in signatures.trim().split(' ')) {
            val (version, value) = candidate.split(',', limit = 2).takeIf { it.size == 2 } ?: continue
            if (version != "v1") continue
            val given = try { Base64.getDecoder().decode(value) } catch (_: IllegalArgumentException) { continue }
            if (MessageDigest.isEqual(expected, given)) matched = true
        }
        return matched
    }

    /** 서명 키. base64 로 풀리지 않거나 비면 null - 기동 가드([PortOneWindowGuard])가 같은 판정으로 막는다. */
    fun keyOf(secret: String): ByteArray? =
        try {
            Base64.getDecoder().decode(secret.removePrefix("whsec_")).takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
            null
        }
}
