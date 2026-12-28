package dev.sumin.skeleton.payment.portone

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "skeleton.payment-portone")
data class PortOneProperties(
    val enabled: Boolean = false,
    /** 라우팅 id - 웹훅 주소 `/api/v1/payments/webhooks/portone` */
    val providerId: String = "portone",
    val clientName: String = "payment-portone",
    /** 포트원 콘솔의 V2 API 시크릿 - `Authorization: PortOne <시크릿>` (env 로만 넘긴다) */
    val apiSecret: String = "",
    /** 웹훅 서명 비밀(`whsec_…`) (env 로만 넘긴다) */
    val webhookSecret: String = "",
    /** 상점 id(공개 값) - 결제창과 API 호출에 같이 싣는다 */
    val storeId: String = "",
    /** 채널 키(공개 값) - 결제창이 어느 PG 채널로 열지 */
    val channelKey: String = "",
    /** 테스트 채널이면 true. 응답의 `channel.type`(`LIVE` · `TEST`)이 이와 다르면 결제를 받지 않는다(모름) - 시험 채널 결제가 실서버에서 확정되지 않게 */
    val testMode: Boolean = false,
    /** 비우면 `https://api.portone.io` (시험의 가짜 서버는 여기에) */
    val baseUrl: String = "",
    val signatureTolerance: Duration = Duration.ofMinutes(5),
    val lookupTimeout: Duration = Duration.ofSeconds(5),
    val refundTimeout: Duration = Duration.ofSeconds(10),
    val supportedCurrencies: Set<String> = emptySet(),
    val supportedCountries: Set<String> = emptySet(),
) {
    val resolvedBaseUrl: String get() = baseUrl.ifBlank { DEFAULT_BASE_URL }.trimEnd('/')

    override fun toString(): String =
        "PortOneProperties(enabled=$enabled, providerId=$providerId, clientName=$clientName, apiSecret=${hidden(apiSecret)}, webhookSecret=${hidden(webhookSecret)}, " +
            "storeId=$storeId, channelKey=$channelKey, testMode=$testMode, baseUrl=$baseUrl, signatureTolerance=$signatureTolerance, lookupTimeout=$lookupTimeout, " +
            "refundTimeout=$refundTimeout, supportedCurrencies=$supportedCurrencies, supportedCountries=$supportedCountries)"

    private fun hidden(value: String) = if (value.isBlank()) "<unset>" else "<redacted>"

    companion object {
        const val DEFAULT_BASE_URL = "https://api.portone.io"
    }
}
