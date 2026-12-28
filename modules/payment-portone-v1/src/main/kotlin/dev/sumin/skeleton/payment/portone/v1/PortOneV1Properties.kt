package dev.sumin.skeleton.payment.portone.v1

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "skeleton.payment-portone-v1")
data class PortOneV1Properties(
    val enabled: Boolean = false,
    /** 라우팅 id - 웹훅 주소 `/api/v1/payments/webhooks/portone-v1/{path-token}` */
    val providerId: String = "portone-v1",
    val clientName: String = "payment-portone-v1",
    /** 포트원 콘솔의 V1 API 키(`imp_key`) (env 로만 넘긴다) */
    val impKey: String = "",
    /** 포트원 콘솔의 V1 API 시크릿(`imp_secret`) (env 로만 넘긴다) */
    val impSecret: String = "",
    /** 가맹점 식별코드(`imp…`, 공개 값) - 결제창 `IMP.init` 에 싣는다 */
    val impCode: String = "",
    /** 채널 키(공개 값) - 결제창 `request_pay` 가 어느 PG 채널로 열지. 비우면 콘솔의 기본 채널 */
    val channelKey: String = "",
    /** 테스트 채널이면 true. 응답의 `sandbox` 가 이 값과 다른 결제는 읽지 않고(모름), true 면 imp_uid 조회에 `include_sandbox=true` 를 붙인다. 장부의 「시험 결제」 표시에도 쓴다 */
    val testMode: Boolean = false,
    /** 비우면 `https://api.iamport.kr` (시험의 가짜 서버는 여기에) */
    val baseUrl: String = "",
    /** 토큰 발급 · 조회(승인 확인 · 맞추기) 한 번의 제한 시간 */
    val lookupTimeout: Duration = Duration.ofSeconds(5),
    val refundTimeout: Duration = Duration.ofSeconds(10),
    val supportedCurrencies: Set<String> = emptySet(),
    val supportedCountries: Set<String> = emptySet(),
) {
    val resolvedBaseUrl: String get() = baseUrl.ifBlank { DEFAULT_BASE_URL }.trimEnd('/')

    override fun toString(): String =
        "PortOneV1Properties(enabled=$enabled, providerId=$providerId, clientName=$clientName, impKey=${hidden(impKey)}, impSecret=${hidden(impSecret)}, " +
            "impCode=$impCode, channelKey=$channelKey, testMode=$testMode, baseUrl=$baseUrl, lookupTimeout=$lookupTimeout, refundTimeout=$refundTimeout, " +
            "supportedCurrencies=$supportedCurrencies, supportedCountries=$supportedCountries)"

    private fun hidden(value: String) = if (value.isBlank()) "<unset>" else "<redacted>"

    companion object {
        const val DEFAULT_BASE_URL = "https://api.iamport.kr"
    }
}
