package dev.sumin.skeleton.payment.danal

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "skeleton.payment-danal")
data class DanalProperties(
    val enabled: Boolean = false,
    /** 라우팅 id */
    val providerId: String = "danal",
    val clientName: String = "payment-danal",
    /** 다날 시크릿 키(`SK_…`) (env 로만 넘긴다) - `Authorization: Basic base64(secretKey + ":")` */
    val secretKey: String = "",
    /** 클라이언트 키(`CL_…`, 공개 값) - 결제창 SDK `DanalPayments(clientKey)` 에 싣는다 */
    val clientKey: String = "",
    /** 계약 때 받은 가맹점 id(CPID) - 승인 · 취소 본문의 `merchantId` */
    val merchantId: String = "",
    /** 표시용 - 시험 키면 true. 장부 화면의 「시험 결제」 표시에만 쓴다 */
    val testMode: Boolean = false,
    /** 비우면 `https://one-api.danalpay.com` (시험의 가짜 서버는 여기에) */
    val baseUrl: String = "",
    /** 승인 호출 한 번의 제한 시간 - 넘으면 결과를 모르는 것으로 읽는다 */
    val confirmTimeout: Duration = Duration.ofSeconds(10),
    val refundTimeout: Duration = Duration.ofSeconds(10),
    /** 다날은 원화만 받는다 */
    val supportedCurrencies: Set<String> = setOf("KRW"),
    val supportedCountries: Set<String> = emptySet(),
) {
    val resolvedBaseUrl: String get() = baseUrl.ifBlank { DEFAULT_BASE_URL }.trimEnd('/')

    override fun toString(): String =
        "DanalProperties(enabled=$enabled, providerId=$providerId, clientName=$clientName, secretKey=${if (secretKey.isBlank()) "<unset>" else "<redacted>"}, " +
            "clientKey=$clientKey, merchantId=$merchantId, testMode=$testMode, baseUrl=$baseUrl, confirmTimeout=$confirmTimeout, refundTimeout=$refundTimeout, " +
            "supportedCurrencies=$supportedCurrencies, supportedCountries=$supportedCountries)"

    companion object {
        const val DEFAULT_BASE_URL = "https://one-api.danalpay.com"
    }
}
