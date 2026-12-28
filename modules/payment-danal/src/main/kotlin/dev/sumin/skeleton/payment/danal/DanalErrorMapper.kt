package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.http.ExternalHttpErrorContext
import dev.sumin.skeleton.common.http.ExternalHttpErrorMapper
import dev.sumin.skeleton.payment.PaymentProviderError
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderTrace
import java.net.URI
import tools.jackson.databind.json.JsonMapper

/**
 * 다날의 HTTP 오류 응답을 [PaymentProviderException] 으로 옮긴다. **본문은 예외에 싣지 않는다** - 꺼내는 것은 문자열 `code` 뿐이다.
 *
 * **확정 거절은 4xx(401 · 429 제외) + 거절 접두어 코드([isRefusal])뿐이다.** 401 은 자격 오류(code `UNAUTHORIZED`)라 돈에 대해 아무것도 말하지 않는다 - 모름.
 * [definitiveAllowed] 가 false 면(취소) 어떤 오류도 확정으로 표시하지 않는다: 「금액이 맞지 않음」 같은 거절이 응답을 잃은 **우리의 앞선 취소**의 결과일 수 있다.
 */
internal class DanalErrorMapper(
    private val providerId: String,
    private val definitiveAllowed: Boolean,
    private val mapper: JsonMapper = JsonMapper.builder().build(),
) : ExternalHttpErrorMapper {
    override fun map(context: ExternalHttpErrorContext): PaymentProviderException {
        val status = context.upstreamStatus
        val raw = codeOf(context.upstreamBody, mapper)
        val code = when {
            status == 401 -> UNAUTHORIZED
            raw != null -> raw
            else -> HTTP_ERROR
        }
        val definitive = definitiveAllowed && status in 400..499 && status != 401 && status != 429 && isRefusal(raw)
        return PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId,
                code = code,
                message = null,
                trace = ProviderTrace(provider = providerId, rawCode = raw, rawStatus = status.toString()),
                upstreamStatus = status,
                retryable = status == 429 || status >= 500,
                definitive = definitive,
                rawBody = null,
            ),
            clientName = context.clientName,
            method = context.method,
            uri = context.uri,
        )
    }

    companion object {
        const val UNAUTHORIZED = "UNAUTHORIZED"
        const val HTTP_ERROR = "HTTP_ERROR"
        const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"

        /** 다날이 「요청이 받아들여지지 않았다」는 뜻으로 쓰는 코드 묶음. 그 밖(처리 중 · 시스템 · 문의 · 기타 · 처음 보는 코드)은 모두 모름이다. */
        private val REFUSAL_PREFIXES = listOf("LIMIT_", "INVALID_", "INACTIVE_", "UNREGISTERED_")

        fun isRefusal(code: String?): Boolean = code != null && REFUSAL_PREFIXES.any { code.startsWith(it) }

        fun codeOf(body: String?, mapper: JsonMapper): String? =
            try {
                body?.let { mapper.readTree(it) }?.get("code")?.takeIf { it.isString }?.asString()?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }

        /** 200 으로 왔지만 성공이 아닌 답. [definitive] 일 때만 장부의 확정 분류(4xx)를 위해 400 으로 싣는다. */
        fun answered(providerId: String, clientName: String, uri: URI, code: String?, definitive: Boolean): PaymentProviderException =
            PaymentProviderException(
                providerError = PaymentProviderError(
                    provider = providerId,
                    code = code ?: UNREADABLE_RESPONSE,
                    message = null,
                    trace = ProviderTrace(provider = providerId, rawCode = code, rawStatus = "200"),
                    upstreamStatus = if (definitive) 400 else 200,
                    retryable = !definitive,
                    definitive = definitive,
                ),
                clientName = clientName,
                method = "POST",
                uri = uri,
            )
    }
}
