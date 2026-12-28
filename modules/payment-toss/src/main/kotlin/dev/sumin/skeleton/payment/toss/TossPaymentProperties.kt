package dev.sumin.skeleton.payment.toss

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("skeleton.payment-toss")
data class TossPaymentProperties(
    val enabled: Boolean = false,
    val providerId: String = "toss",
    val clientName: String = "payment-toss",
    val secretKey: String = "",
    val baseUrl: String = DEFAULT_BASE_URL,
    val confirmPath: String = "/v1/payments/confirm",
    val cancelPath: String = "/v1/payments/{paymentKey}/cancel",
    val supportedCurrencies: Set<String> = setOf("KRW"),
    val supportedCountries: Set<String> = setOf("KR"),
    /** 결제창을 여는 공개 키(`test_ck_…`/`live_ck_…`). 서버가 `checkout` 응답으로 프론트에 준다 — 프론트 환경변수를 두지 않는다. */
    val clientKey: String = "",
    val lookupPath: String = "/v1/payments/{paymentKey}",
    val lookupByOrderPath: String = "/v1/payments/orders/{orderId}",
    /** 조회 한 번의 제한 시간(요청 단위). 클라이언트 단위 `skeleton.http.clients.payment-toss.response-timeout` 보다 짧을 때만 뜻이 있다. */
    val lookupTimeout: Duration = Duration.ofSeconds(10),
    /** 보호 환경(stage · prod)에서 테스트 키로 서는 것을 일부러 허락한다(사업자등록 전의 시연 배포). */
    val allowTestKeysInProtectedEnv: Boolean = false,
    /**
     * 결제창 안에서 바로 열 간편결제(`NAVERPAY` · `KAKAOPAY` · `TOSSPAY` …, [TossEasyPays.CODES]). 기본 빈 목록 = 카드 단추 하나, 지금과 같다.
     * checkout 응답에 실려 프론트가 단추를 하나씩 그린다. 상점 계약(MID)에 있는 것만 열린다. 모르는 코드는 기동 실패.
     */
    val easyPays: List<String> = emptyList(),
    /** 정산 조회(`GET /v1/settlements`) — `skeleton.payment.settlement-reconcile.enabled` 일 때만 쓴다. */
    val settlementPath: String = "/v1/settlements",
    /** 정산 조회 한 페이지의 줄 수(토스 최대 5000). */
    // 정산 줄 한 줄은 카드 · 수수료 칸까지 1KB 안팎 — 5000 줄 한 쪽은 skeleton.http.max-in-memory-size(기본 2MB)를 넘을 수 있어 1000 을 기본으로 둔다
    val settlementPageSize: Int = 1000,
    /**
     * 정산 조회 한 번의 제한 시간 — 토스는 최대 60초 걸릴 수 있다며 60초 이상을 권한다. 요청 단위라 클라이언트 단위
     * `skeleton.http.clients.<settlement-client-name>.response-timeout` 보다 길어질 수 없다 — 그 값도 같이 올린다(짧으면 기동 경고).
     */
    val settlementTimeout: Duration = Duration.ofSeconds(60),
    /** 정산 조회만 쓰는 외부 HTTP 클라이언트 이름 — 승인 클라이언트(`client-name`)의 응답 제한을 60초로 올리면 승인 쪽 가드(`reconcile.first-delay`)에 걸려 따로 둔다. */
    val settlementClientName: String = "payment-toss-settlement",
) {
    init {
        TossEasyPays.normalize(easyPays)
        require(settlementPageSize in 1..5000) { "skeleton.payment-toss.settlement-page-size must be between 1 and 5000" }
    }

    /** 시크릿 키를 찍지 않는다(`PaymentProperties.Webhook` 과 같은 방식) — 설정을 로그 · 예외 메시지에 찍어도 새지 않게. 주소(`baseUrl`)도 값 대신 기본값인지만 말한다(가드가 주소 값을 일부러 안 적는 것과 같다). */
    override fun toString(): String =
        "TossPaymentProperties(enabled=$enabled, providerId=$providerId, clientName=$clientName, secretKey=${if (secretKey.isBlank()) "<unset>" else "<redacted>"}, " +
            "baseUrl=${if (baseUrl == DEFAULT_BASE_URL) "<default>" else "<set>"}, confirmPath=$confirmPath, cancelPath=$cancelPath, supportedCurrencies=$supportedCurrencies, supportedCountries=$supportedCountries, " +
            "clientKey=$clientKey, lookupPath=$lookupPath, lookupByOrderPath=$lookupByOrderPath, lookupTimeout=$lookupTimeout, allowTestKeysInProtectedEnv=$allowTestKeysInProtectedEnv, easyPays=$easyPays, " +
            "settlementPath=$settlementPath, settlementPageSize=$settlementPageSize, settlementTimeout=$settlementTimeout, settlementClientName=$settlementClientName)"
}

private const val DEFAULT_BASE_URL = "https://api.tosspayments.com"

/** 토스 `easyPay` 코드표(https://docs.tosspayments.com/codes/enum-codes). 오타를 기동 때 막으려고 설정을 이 표로 거른다. */
object TossEasyPays {
    val CODES = setOf("TOSSPAY", "NAVERPAY", "KAKAOPAY", "SAMSUNGPAY", "LPAY", "PAYCO", "SSG", "APPLEPAY", "PINPAY")

    /** 앞뒤 공백 · 대소문자를 정리하고 중복을 빼 순서를 지킨다. 표에 없는 코드가 있으면 던진다. */
    fun normalize(codes: List<String>): List<String> {
        val cleaned = codes.map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val unknown = cleaned.filterNot { it in CODES }
        require(unknown.isEmpty()) { "skeleton.payment-toss.easy-pays has unknown code(s) $unknown - Toss easyPay codes: ${CODES.sorted()}" }
        return cleaned.distinct()
    }
}
