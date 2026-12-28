package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.common.http.ExternalHttpErrorContext
import dev.sumin.skeleton.common.http.ExternalHttpErrorMapper
import dev.sumin.skeleton.payment.PaymentProviderError
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderTrace
import tools.jackson.databind.json.JsonMapper

/**
 * 포트원 V2 의 오류 응답(`{"type","message"}`)을 [PaymentProviderException] 으로 옮긴다. **본문은 예외에 싣지 않는다** - 꺼내 쓰는 것은 모양이 맞는 `type` 뿐이다(`message` 는 버린다).
 *
 * **확정 거절은 허용 목록으로만 정한다**([DEFINITIVE_CODES]): 코드가 목록에 있고 4xx 일 때만 `definitive=true`, 그 밖(새 코드 · 5xx · 해석 불가)은 모름이다.
 * [definitiveAllowed] 가 false 면 어떤 오류도 확정으로 표시하지 않는다 - 조회의 오류는 돈에 대해 아무것도 말하지 않는다.
 */
class PortOneErrorMapper(
    private val providerId: String,
    private val definitiveAllowed: Boolean = true,
    private val mapper: JsonMapper = JsonMapper.builder().build(),
) : ExternalHttpErrorMapper {
    override fun map(context: ExternalHttpErrorContext): PaymentProviderException {
        val code = codeOf(context.upstreamBody)
        return PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId,
                code = code,
                message = null,
                trace = ProviderTrace(provider = providerId, rawCode = code, rawStatus = context.upstreamStatus.toString()),
                upstreamStatus = context.upstreamStatus,
                retryable = context.upstreamStatus == 429 || context.upstreamStatus >= 500,
                definitive = definitiveAllowed && context.upstreamStatus in 400..499 && code in DEFINITIVE_CODES,
                rawBody = null,
            ),
            clientName = context.clientName,
            method = context.method,
            uri = context.uri,
        )
    }

    private fun codeOf(body: String): String? =
        try {
            mapper.readTree(body)?.get("type")?.takeIf { it.isString }?.asString()?.takeIf(SAFE_CODE::matches)
        } catch (_: Exception) {
            null
        }

    companion object {
        /**
         * 취소(`POST /payments/{id}/cancel`)가 **아무 일도 하지 않았다**고 읽어도 되는 코드 - 요청 모양 · 인증 · 권한.
         * `CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN` · `PAYMENT_ALREADY_CANCELLED` · `CANCEL_AMOUNT_EXCEEDS_CANCELLABLE_AMOUNT` 는 응답을 잃은 **우리의 앞선 취소**가 이미 된 결과일 수 있어 모름으로 둔다(조회가 가린다).
         * 출처: 포트원 V2 OpenAPI `CancelPaymentError` (https://developers.portone.io/api/rest-v2/payment).
         */
        val DEFINITIVE_CODES = setOf("INVALID_REQUEST", "UNAUTHORIZED", "FORBIDDEN")
        private val SAFE_CODE = Regex("[A-Z_]{1,80}")
    }
}
