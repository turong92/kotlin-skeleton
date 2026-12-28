package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.common.http.ExternalHttpErrorContext
import dev.sumin.skeleton.common.http.ExternalHttpErrorMapper
import dev.sumin.skeleton.payment.PaymentProviderError
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderTrace
import tools.jackson.databind.json.JsonMapper

/**
 * 아임포트(포트원 V1)의 HTTP 오류 응답(`{"code","message","response"}`)을 [PaymentProviderException] 으로 옮긴다. **본문은 예외에 싣지 않는다** - 꺼내는 것은 숫자 `code` 뿐이다(`message` 는 버린다).
 *
 * **확정 거절은 `401` 하나다**: 토큰이 거절되면 요청은 처리되지 않았다. V1 은 거절 이유를 코드로 나누지 않아(대부분 `code=-1` + 사람 말 `message`)
 * 「이미 취소됨」 · 「잔액(checksum) 불일치」처럼 응답을 잃은 **우리의 앞선 취소**가 낳았을 수 있는 거절과 요청 모양 오류를 가를 수 없다 - 그래서 그 밖은 모두 모름이다(조회가 가린다).
 * [definitiveAllowed] 가 false 면 어떤 오류도 확정으로 표시하지 않는다 - 조회 · 토큰 발급의 오류는 돈에 대해 아무것도 말하지 않는다.
 */
internal class PortOneV1ErrorMapper(
    private val providerId: String,
    private val definitiveAllowed: Boolean = true,
    private val mapper: JsonMapper = JsonMapper.builder().build(),
) : ExternalHttpErrorMapper {
    override fun map(context: ExternalHttpErrorContext): PaymentProviderException {
        val status = context.upstreamStatus
        val code = if (status == 401) UNAUTHORIZED else HTTP_ERROR
        return PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId,
                code = code,
                message = null,
                trace = ProviderTrace(provider = providerId, rawCode = codeOf(context.upstreamBody), rawStatus = status.toString()),
                upstreamStatus = status,
                retryable = status == 429 || status >= 500,
                definitive = definitiveAllowed && status == 401,
                rawBody = null,
            ),
            clientName = context.clientName,
            method = context.method,
            uri = context.uri,
        )
    }

    private fun codeOf(body: String): String? =
        try {
            mapper.readTree(body)?.get("code")?.takeIf { it.isIntegralNumber }?.asLong()?.toString()
        } catch (_: Exception) {
            null
        }

    companion object {
        const val UNAUTHORIZED = "UNAUTHORIZED"
        const val HTTP_ERROR = "HTTP_ERROR"
    }
}
