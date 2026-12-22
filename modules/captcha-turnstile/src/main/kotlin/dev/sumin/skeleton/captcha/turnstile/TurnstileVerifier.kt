package dev.sumin.skeleton.captcha.turnstile

import com.fasterxml.jackson.annotation.JsonProperty
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.http.ExternalHttpTimeoutException
import java.time.Duration
import java.util.UUID
import org.slf4j.LoggerFactory

data class TurnstileVerification(
    val success: Boolean,
    val errorCodes: List<String> = emptyList(),
    val hostname: String? = null,
    val action: String? = null,
    val challengeTs: String? = null,
) {
    companion object {
        fun failed(vararg codes: String) = TurnstileVerification(success = false, errorCodes = codes.toList())
    }
}

/** Cloudflare siteverify 응답 */
data class TurnstileSiteverifyResponse(
    val success: Boolean = false,
    @param:JsonProperty("error-codes") @get:JsonProperty("error-codes") val errorCodes: List<String> = emptyList(),
    val hostname: String? = null,
    val action: String? = null,
    @param:JsonProperty("challenge_ts") @get:JsonProperty("challenge_ts") val challengeTs: String? = null,
)

/**
 * 프론트 위젯이 준 토큰(`cf-turnstile-response`)을 Cloudflare 에 검증한다.
 * 연결 끊김(IOException)은 같은 `idempotency_key` 로 새 연결에서 한 번 더 시도한다. 네트워크 오류·타임아웃은 예외 대신 `success=false, errorCodes=[internal-error]` 로 돌려준다 (호출자가 폼 에러로 처리).
 */
class TurnstileVerifier(
    private val http: ExternalHttpClient,
    private val propertiesOf: () -> TurnstileProperties,
) {
    /** 프로젝트 모드에서는 [propertiesOf] 가 검증할 때마다 지금 프로젝트의 비밀 키 · 기대 hostname 을 준다 */
    constructor(http: ExternalHttpClient, properties: TurnstileProperties) : this(http, { properties })

    private val log = LoggerFactory.getLogger(javaClass)

    fun verify(token: String?, remoteIp: String? = null): TurnstileVerification {
        val properties = propertiesOf()
        if (token.isNullOrBlank()) return TurnstileVerification.failed("missing-input-response")
        val form = buildMap {
            put("secret", properties.secretKey)
            put("response", token)
            remoteIp?.takeIf { it.isNotBlank() }?.let { put("remoteip", it) }
            // verify 한 번에 키 하나 — 재시도가 같은 키를 실어야 첫 시도가 이미 토큰을 소비했어도 Cloudflare 가 같은 답을 돌려준다(토큰은 한 번만 검증된다)
            put("idempotency_key", UUID.randomUUID().toString())
        }
        val response = try {
            call(properties, form) ?: return TurnstileVerification.failed("internal-error")
        } catch (ex: Exception) {
            // 연결 풀의 낡은 연결이 끊긴 것(Connection reset)은 사용자 잘못도 Cloudflare 판정도 아니다 — 새 연결로 한 번만 다시 해 본다
            // 타임아웃은 연결 타임아웃(원인이 IOException)도 다시 하지 않는다 — 이미 다 기다렸고, 한 번 더 하면 요청이 두 배로 묶인다
            val again = if (ex !is ExternalHttpTimeoutException && isConnectionDrop(ex)) {
                log.info("Turnstile siteverify connection dropped, retrying once: {}", ex.message)
                runCatching { call(properties, form) }
                    .onFailure { log.warn("Turnstile siteverify retry failed: {}", it.message) }
                    .getOrNull()
            } else null
            if (again == null) {
                log.warn("Turnstile siteverify call failed: {}", ex.message)
                return TurnstileVerification.failed("internal-error")
            }
            again
        }
        val checks = mutableListOf<String>()
        if (properties.expectedHostname.isNotBlank() && response.hostname != properties.expectedHostname) checks += "hostname-mismatch"
        if (properties.expectedAction.isNotBlank() && response.action != properties.expectedAction) checks += "action-mismatch"
        return TurnstileVerification(
            success = response.success && checks.isEmpty(),
            errorCodes = response.errorCodes + checks,
            hostname = response.hostname,
            action = response.action,
            challengeTs = response.challengeTs,
        )
    }

    private fun call(properties: TurnstileProperties, form: Map<String, String>): TurnstileSiteverifyResponse? =
        http.postForm(CLIENT_NAME, properties.siteverifyUrl, form, TurnstileSiteverifyResponse::class.java)
            .block(properties.timeout.coerceAtLeast(Duration.ofMillis(100)))

    private fun isConnectionDrop(ex: Throwable): Boolean =
        generateSequence(ex) { it.cause?.takeIf { cause -> cause !== it } }.take(8).any { it is java.io.IOException }

    companion object {
        /** platform outbound HTTP 클라이언트 이름 (`skeleton.http.clients.turnstile.*` 로 타임아웃 등 조정 가능) */
        const val CLIENT_NAME = "turnstile"
    }
}
