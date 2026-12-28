package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.payment.PaymentProviderError
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderTrace
import java.time.Instant
import org.springframework.http.HttpHeaders
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule

/**
 * 포트원 V2 REST 호출 한 겹: 단건 조회(`GET /payments/{id}`)와 취소(`POST /payments/{id}/cancel`).
 * 조회 응답은 이 결제 · 이 상점 · 이 모드(실 / 시험 채널)의 것인지 대조한 뒤에만 돌려준다.
 */
internal class PortOneApi(
    private val httpClient: ExternalHttpClient,
    private val properties: PortOneProperties,
) {
    private val providerId = properties.providerId
    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val lookupMapper = PortOneErrorMapper(providerId, definitiveAllowed = false)
    private val cancelMapper = PortOneErrorMapper(providerId)

    /** 조회. 포트원의 `PAYMENT_NOT_FOUND` 404 만 null(결제 없음) - 앞단 프록시 · 틀린 `base-url` 의 404 는 모름이다(창 마감 장부는 null 을 「닫아도 된다」로 읽는다). */
    fun find(id: String): JsonNode? = try {
        fetch(id)
    } catch (e: PaymentProviderException) {
        if (e.providerError.upstreamStatus == 404 && e.providerError.code == NOT_FOUND) null else throw e
    }

    private fun fetch(id: String): JsonNode {
        if (!SAFE_ID.matches(id)) throw unreadable()
        val response = requireNotNull(
            httpClient.get(clientName = properties.clientName, path = "/payments/{id}", responseType = String::class.java) {
                baseUrl(properties.resolvedBaseUrl)
                uriVariable("id", id)
                if (properties.storeId.isNotBlank()) queryParam("storeId", properties.storeId)
                header(HttpHeaders.AUTHORIZATION, "PortOne ${properties.apiSecret}")
                timeout(properties.lookupTimeout)
                loggingTag("payment.portone.lookup")
                errorMapper(lookupMapper)
            }.block(),
        )
        val payment = read(response) ?: throw unreadable()
        if (payment.text("id") != id) throw unreadable()
        if (properties.storeId.isNotBlank() && payment.text("storeId") != properties.storeId) throw unreadable()
        checkMode(payment)
        return payment
    }

    /**
     * 시험 채널 결제는 실서버에서, 실 채널 결제는 시험 게이트웨이에서 읽지 않는다 - 결제창의 채널 키는 브라우저가 고르므로 같은 상점의 시험 채널로 돈 없이 「결제」할 수 있다.
     * 돈이 오간 상태(`PAID` 등)는 OpenAPI 에서 `channel` 이 필수라 없으면 모름이다.
     */
    private fun checkMode(payment: JsonNode) {
        val channel = payment.get("channel")?.takeIf { it.isObject }
        if (channel == null) {
            if (payment.text("status") in CHANNEL_REQUIRED) throw unreadable()
            return
        }
        if (channel.text("type") != if (properties.testMode) "TEST" else "LIVE") throw unreadable()
    }

    fun cancel(id: String, body: Map<String, Any>): JsonNode {
        if (!SAFE_ID.matches(id)) throw unreadable()
        val response = requireNotNull(
            httpClient.post(clientName = properties.clientName, path = "/payments/{id}/cancel", body = body, responseType = String::class.java) {
                baseUrl(properties.resolvedBaseUrl)
                uriVariable("id", id)
                header(HttpHeaders.AUTHORIZATION, "PortOne ${properties.apiSecret}")
                timeout(properties.refundTimeout)
                loggingTag("payment.portone.cancel")
                errorMapper(cancelMapper)
            }.block(),
        )
        return read(response)?.get("cancellation")?.takeIf { it.isObject } ?: throw unreadable()
    }

    fun read(text: String): JsonNode? = try {
        mapper.readTree(text)?.takeIf { it.isObject }
    } catch (_: Exception) {
        null
    }

    fun unreadable(code: String = UNREADABLE_RESPONSE): PaymentProviderException =
        PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId, code = code, message = null, trace = ProviderTrace(provider = providerId, rawCode = code), upstreamStatus = 200, retryable = true,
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
        const val NOT_FOUND = "PAYMENT_NOT_FOUND"
        const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,100}")
        private val CHANNEL_REQUIRED = setOf("PAID", "PARTIAL_CANCELLED", "CANCELLED", "VIRTUAL_ACCOUNT_ISSUED", "PAY_PENDING")
    }
}

internal fun JsonNode?.text(name: String): String? = this?.get(name)?.takeIf { it.isString || it.isNumber }?.asString()?.takeIf { it.isNotBlank() }

internal fun JsonNode?.instant(name: String): Instant? = text(name)?.let { runCatching { Instant.parse(it) }.getOrNull() }
