package dev.sumin.skeleton.payment.toss

import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.payment.PaymentMode
import dev.sumin.skeleton.payment.PaymentSettlementLimitException
import dev.sumin.skeleton.payment.PaymentSettlementSource
import dev.sumin.skeleton.payment.SettlementTransaction
import dev.sumin.skeleton.payment.SettlementTransactionKind
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Base64
import org.springframework.http.HttpHeaders

/**
 * 토스 정산 조회(`GET /v1/settlements`, 매출일 `soldDate` 기준)로 하루치 거래를 읽는다 — 대사는 `payment` 의 `SettlementReconcileTaskHandler` 가 한다.
 * 응답은 배열뿐이고 마지막 페이지 표시가 없다: page 1 부터 넘기며 **빈 배열이거나 size 보다 적게 오면** 끝. 결제 줄은 `cancel` 이 null, 취소 줄은 `cancel` 객체를 싣는다.
 * 줄의 칸이 비면(결제 키 · 금액 · 시각) 그 읽기를 실패시킨다 — 줄을 버리면 「결제사엔 없음」으로 잘못 읽힌다. 단건 모드만(프로젝트 모드는 만들지 않는다).
 */
class TossSettlementSource(
    private val httpClient: ExternalHttpClient,
    private val properties: TossPaymentProperties,
) : PaymentSettlementSource {
    override val providerId: String = properties.providerId
    override val mode: PaymentMode = TossApiKey.parse(properties.secretKey)?.mode ?: PaymentMode.UNKNOWN

    /** 토스 문서는 날짜의 시간대를 적지 않는다 — 시각 예시가 모두 `+09:00` 이라 한국 시간으로 본다(가정). */
    override val zone: ZoneId = ZoneId.of("Asia/Seoul")

    // 정산 조회의 오류는 돈에 대해 아무것도 말하지 않는다 — 확정으로 읽히지 않게 한다
    private val errorMapper = TossPaymentErrorMapper(providerId = providerId, definitiveAllowed = false)

    override fun transactions(from: LocalDate, to: LocalDate, maxCalls: Int): List<SettlementTransaction> {
        val all = mutableListOf<SettlementTransaction>()
        var page = 1
        while (true) {
            if (page > maxCalls) throw PaymentSettlementLimitException("toss settlements $from..$to need more than $maxCalls calls")
            val rows = fetch(from, to, page)
            rows.mapTo(all) { it.toTransaction() }
            if (rows.size < properties.settlementPageSize) return all
            page++
        }
    }

    private fun fetch(from: LocalDate, to: LocalDate, page: Int): List<TossSettlementRow> =
        requireNotNull(
            httpClient.getResponse(properties.settlementClientName, properties.settlementPath, Array<TossSettlementRow>::class.java) {
                baseUrl(properties.baseUrl)
                queryParam("startDate", from.toString())
                queryParam("endDate", to.toString())
                queryParam("page", page)
                queryParam("size", properties.settlementPageSize)
                header(HttpHeaders.AUTHORIZATION, "Basic " + Base64.getEncoder().encodeToString("${properties.secretKey.trim()}:".toByteArray(StandardCharsets.UTF_8)))
                vendorTraceHeaders(*TossPaymentErrorMapper.TOSS_TRACE_HEADERS.toTypedArray())
                loggingTag("payment.toss.settlements")
                errorMapper(errorMapper)
                timeout(properties.settlementTimeout)
            }.block(),
        ).body.toList()

    private fun TossSettlementRow.toTransaction(): SettlementTransaction {
        val cancel = cancel
        val payout = payOutAmount ?: unreadable("payOutAmount")
        return SettlementTransaction(
            providerPaymentId = paymentKey?.takeIf { it.isNotBlank() } ?: unreadable("paymentKey"),
            orderId = orderId?.takeIf { it.isNotBlank() },
            amount = Math.abs((if (cancel == null) amount else cancel.cancelAmount) ?: unreadable("amount")),
            currency = currency?.takeIf { it.isNotBlank() } ?: unreadable("currency"),
            kind = if (cancel == null) SettlementTransactionKind.PAYMENT else SettlementTransactionKind.CANCEL,
            occurredAt = OffsetDateTime.parse((if (cancel == null) approvedAt else cancel.canceledAt) ?: unreadable("time")).toInstant(),
            fee = fee(payout),
            payout = payout,
            payoutDate = paidOutDate?.takeIf { it.isNotBlank() }?.let(LocalDate::parse),
            transactionKey = (cancel?.transactionKey?.takeIf { it.isNotBlank() } ?: transactionKey)?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * 수수료 = `amount − payOutAmount`(부호 그대로) — 문서가 보장하는 식은 「payOutAmount = amount − fee」뿐이다.
     * `fees[]` 합은 쓰지 않는다: 카드사 · 토스가 부담하는 무이자 할부(`INSTALLMENT_DISCOUNT`)가 섞이면 상점이 낸 돈보다 커질 수 있다.
     * `fees[]` 가 있는데 합이 그 식과 다르면 어느 쪽도 고르지 않고 null(「모름」, 수수료 줄을 적지 않는다). 금액이 비어도 null.
     * 취소 줄은 최상위 amount 가 그 취소 금액의 음수(`amount == −cancelAmount`)이고 amount 와 payOutAmount 의 부호가 같을 때만 낸다 —
     * 취소 줄 칸의 뜻은 문서에 없다(최상위 amount 가 원래 결제 금액이면 결제 금액 전체가, 크기만 온 양수 줄이면 되돌린 수수료가 「더 낸 수수료」로 읽힌다).
     */
    private fun TossSettlementRow.fee(payout: Long): Long? {
        val amount = amount ?: return null
        cancel?.let { if (it.cancelAmount == null || amount != -it.cancelAmount || java.lang.Long.signum(amount) != java.lang.Long.signum(payout)) return null }
        val fee = amount - payout
        val listed = fees?.map { it.fee ?: return null }?.sum() ?: return fee
        return fee.takeIf { it == listed }
    }

    /** 정산 줄에 `fees[]` · `payOutAmount` 를 싣는다 — 대사가 켜져 있으면 수수료 줄을 적는다. */
    override val reportsFees: Boolean get() = true

    /** 칸 이름만 싣는다 — 응답 값(개인정보가 섞일 수 있다)은 싣지 않는다. */
    private fun unreadable(field: String): Nothing = throw IllegalStateException("toss settlement row without $field")
}

/** 정산 줄 중 대사 · 수수료에 쓰는 칸만 읽는다(카드 · 구매자 칸은 읽지 않는다). */
internal data class TossSettlementRow(
    val paymentKey: String? = null,
    val transactionKey: String? = null,
    val orderId: String? = null,
    val currency: String? = null,
    val amount: Long? = null,
    val approvedAt: String? = null,
    val fees: List<TossSettlementFee>? = null,
    val payOutAmount: Long? = null,
    val paidOutDate: String? = null,
    val cancel: TossSettlementCancel? = null,
)

internal data class TossSettlementFee(
    val type: String? = null,
    val fee: Long? = null,
)

internal data class TossSettlementCancel(
    val cancelAmount: Long? = null,
    val canceledAt: String? = null,
    val transactionKey: String? = null,
)
