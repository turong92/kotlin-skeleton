package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.payment.PaymentProviderError
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderTrace
import java.time.Duration
import java.time.Instant
import org.springframework.http.HttpHeaders
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * 아임포트 REST 호출 한 겹: 접근 토큰(`POST /users/getToken`)을 들고 부르고, 응답 래퍼 `{code, message, response}` 를 벗긴다.
 * - 토큰은 30분짜리다. 만료 [REFRESH_BEFORE] 전까지 같은 토큰을 쓰고 그 뒤 새로 받는다(만료 시각은 응답의 `expired_at − now` 를 우리 시계에 더해 잰다 - 두 시계가 어긋나도 된다).
 * - `401` 을 받으면 토큰을 버린다(다음 호출이 새로 받는다). 다시 보내지는 않는다 - 장부가 다시 묻는다.
 * - HTTP 200 이어도 `code != 0` 이면 실패다(포트원: 「응답 코드가 200이라도 응답 body의 code가 0이 아니면 … 실패」). 이유(`message`)는 싣지 않는다.
 */
internal class PortOneV1Api(
    private val httpClient: ExternalHttpClient,
    private val properties: PortOneV1Properties,
    private val time: TimeProvider,
) {
    private val providerId = properties.providerId
    private val mapper = JsonMapper.builder().build()
    private val lookupMapper = PortOneV1ErrorMapper(providerId, definitiveAllowed = false)
    private val cancelMapper = PortOneV1ErrorMapper(providerId)
    private var token: String? = null
    private var refreshAt: Instant = Instant.MIN
    private var failure: RuntimeException? = null
    private var failedUntil: Instant = Instant.MIN

    /**
     * 조회. 아임포트 모양의 답(`{"code": …}`)을 단 `404` 만 null(결제 없음) - 앞단 프록시의 404 는 모름이다(창 마감 장부는 null 을 「닫아도 된다」로 읽는다).
     * 토큰 발급은 이 판정 밖이다 - 아임포트도 모르는 주소에 같은 모양의 404 를 내므로, 틀린 `base-url` 은 토큰에서 늘 오류로 깨진다.
     */
    fun find(path: String, id: String, query: Map<String, String> = emptyMap()): JsonNode? {
        val auth = token()
        return try {
            call(auth) {
                httpClient.get(clientName = properties.clientName, path = path, responseType = String::class.java) {
                    baseUrl(properties.resolvedBaseUrl)
                    uriVariable("id", id)
                    query.forEach { (name, value) -> queryParam(name, value) }
                    header(HttpHeaders.AUTHORIZATION, auth)
                    timeout(properties.lookupTimeout)
                    loggingTag("payment.portone-v1.lookup")
                    errorMapper(lookupMapper)
                }.block()
            }
        } catch (e: PaymentProviderException) {
            if (e.providerError.upstreamStatus == 404 && e.providerError.trace.rawCode != null) null else throw e
        }
    }

    fun cancel(body: Map<String, Any>): JsonNode = call(token()) { auth ->
        httpClient.post(clientName = properties.clientName, path = "/payments/cancel", body = body, responseType = String::class.java) {
            baseUrl(properties.resolvedBaseUrl)
            header(HttpHeaders.AUTHORIZATION, auth)
            timeout(properties.refundTimeout)
            loggingTag("payment.portone-v1.cancel")
            errorMapper(cancelMapper)
        }.block()
    }

    private fun call(auth: String, send: (String) -> String?): JsonNode {
        val text = try {
            send(auth)
        } catch (e: PaymentProviderException) {
            if (e.providerError.upstreamStatus == 401) forget(auth)
            throw e
        }
        return unwrap(text)
    }

    /** 발급이 실패하면 [TOKEN_FAILURE_PAUSE] 동안 그 실패를 그대로 돌려준다 - 아임포트 장애 때 요청마다 이 잠금 뒤에서 제한 시간씩 줄 서지 않게. */
    @Synchronized
    private fun token(): String {
        val now = time.now()
        token?.takeIf { now.isBefore(refreshAt) }?.let { return it }
        failure?.takeIf { now.isBefore(failedUntil) }?.let { throw it }
        return try {
            issue(now)
        } catch (e: RuntimeException) {
            failure = e
            failedUntil = now.plus(TOKEN_FAILURE_PAUSE)
            throw e
        }
    }

    private fun issue(now: Instant): String {
        val text = httpClient.post(
            clientName = properties.clientName,
            path = "/users/getToken",
            body = mapOf("imp_key" to properties.impKey, "imp_secret" to properties.impSecret),
            responseType = String::class.java,
        ) {
            baseUrl(properties.resolvedBaseUrl)
            timeout(properties.lookupTimeout)
            loggingTag("payment.portone-v1.token")
            errorMapper(lookupMapper)
        }.block()
        val answer = unwrap(text)
        val value = answer.get("access_token")?.takeIf { it.isString }?.asString()?.takeIf { it.isNotBlank() } ?: throw unreadable()
        val expiredAt = answer.get("expired_at")?.takeIf { it.isIntegralNumber }?.asLong() ?: throw unreadable()
        val serverNow = answer.get("now")?.takeIf { it.isIntegralNumber }?.asLong() ?: throw unreadable()
        token = value
        refreshAt = now.plusSeconds(expiredAt - serverNow).minus(REFRESH_BEFORE)
        failure = null
        return value
    }

    @Synchronized
    private fun forget(used: String) {
        if (token == used) token = null
    }

    private fun unwrap(text: String?): JsonNode {
        val root = try {
            text?.let { mapper.readTree(it) }?.takeIf { it.isObject }
        } catch (_: Exception) {
            null
        } ?: throw unreadable()
        val code = root.get("code")?.takeIf { it.isIntegralNumber }?.asLong() ?: throw unreadable()
        if (code != 0L) throw unreadable(NONZERO_CODE, rawCode = code.toString())
        return root.get("response")?.takeIf { it.isObject } ?: throw unreadable()
    }

    fun unreadable(code: String = UNREADABLE_RESPONSE, rawCode: String = code): PaymentProviderException =
        PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId, code = code, message = null, trace = ProviderTrace(provider = providerId, rawCode = rawCode), upstreamStatus = 200, retryable = true,
            ),
            clientName = properties.clientName,
            method = "HTTP",
            uri = java.net.URI.create(properties.resolvedBaseUrl),
        )

    /** 확정 거절 - 포트원이 이 결제는 없다 · 실패했다고 답했다. [status] 는 장부의 확정 분류(4xx 만)를 위한 값이다. */
    fun declined(code: String, status: Int): PaymentProviderException =
        PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId, code = code, message = null, trace = ProviderTrace(provider = providerId, rawCode = code), upstreamStatus = status, retryable = false, definitive = true,
            ),
            clientName = properties.clientName,
            method = "GET",
            uri = java.net.URI.create(properties.resolvedBaseUrl),
        )

    companion object {
        val REFRESH_BEFORE: Duration = Duration.ofMinutes(1)
        val TOKEN_FAILURE_PAUSE: Duration = Duration.ofSeconds(10)
        const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
        const val NONZERO_CODE = "RESPONSE_CODE_NOT_ZERO"
    }
}

internal fun JsonNode?.text(name: String): String? = this?.get(name)?.takeIf { it.isString || it.isNumber }?.asString()?.takeIf { it.isNotBlank() }

/** 아임포트의 시각은 유닉스 초, 「아직 아님」은 0 이다. */
internal fun JsonNode?.epoch(name: String): Instant? = this?.get(name)?.takeIf { it.isIntegralNumber }?.asLong()?.takeIf { it > 0 }?.let(Instant::ofEpochSecond)
