package dev.sumin.skeleton.payment

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 결제사 정산 내역의 거래 한 줄이 결제(승인)인가 취소인가. */
enum class SettlementTransactionKind { PAYMENT, CANCEL }

/**
 * 결제사 정산 내역의 거래 한 줄 — 대사에 쓰는 칸만. [amount] 는 결제면 결제 금액, 취소면 그 취소의 금액(양수).
 * [occurredAt] 은 결제면 승인 시각, 취소면 취소 시각 — 대사는 이 시각이 맞추는 날([PaymentSettlementSource.zone] 의 하루) 안인 줄만 판정한다.
 */
data class SettlementTransaction(
    val providerPaymentId: String,
    /** 결제사에 넘긴 우리 주문 id. 결제사가 돌려주지 않으면 null. */
    val orderId: String?,
    val amount: Long,
    val currency: String,
    val kind: SettlementTransactionKind,
    val occurredAt: Instant,
    /** 결제사가 말한 이 줄의 수수료(부호 그대로 — 되돌린 수수료는 음수). 모르면 null — 대사가 수수료 줄을 적지 않는다(추정하지 않는다). */
    val fee: Long? = null,
    /** 결제사가 말한 지급액(토스 `payOutAmount`). 모르면 null. */
    val payout: Long? = null,
    /** 결제사가 말한 지급 날짜(토스 `paidOutDate`). */
    val payoutDate: LocalDate? = null,
    /** 취소 줄의 결제사 거래 키(토스 `transactionKey` = 장부 환불의 `providerRefundId`). 취소 줄의 수수료를 그 환불에 잇는다. */
    val transactionKey: String? = null,
)

/**
 * 결제사 정산 내역(하루치 거래 목록)을 읽는 확장 지점 — 결제사 모듈이 구현해 빈으로 둔다(지금은 `payment-toss`).
 * 장부와 맞추는 일은 [SettlementReconcileTaskHandler] 가 한다. 구현은 장부를 모르고 돈을 움직이지 않는다(읽기만).
 */
interface PaymentSettlementSource {
    val providerId: String

    /** 지금 끼운 키의 모드 — 같은 모드의 장부 주문과만 맞춘다. */
    val mode: PaymentMode

    /** 결제사가 날짜를 끊는 시간대(토스: Asia/Seoul). 맞추는 「하루」도 이 시간대다. */
    val zone: ZoneId

    /** 정산 줄에 수수료 · 지급액을 실어 주는가 — 참이면 대사를 켰을 때 [PaymentFeeSources] 에 든다. */
    val reportsFees: Boolean get() = false

    /**
     * 결제사 정산 날짜 [from] ~ [to](둘 다 포함)의 거래 전부. 페이지를 넘겨 다 모은다 — 결제사 호출이 [maxCalls] 번을 넘어야 하면
     * [PaymentSettlementLimitException] 을 던진다(잘린 목록으로 「결제사엔 없음」을 판정하지 않게). 그 밖의 실패는 무엇이든 던진다(대사가 다음 시도로 넘긴다).
     */
    fun transactions(from: LocalDate, to: LocalDate, maxCalls: Int): List<SettlementTransaction>
}

/** 정산 내역이 호출 상한 안에 다 오지 않았다 — 다시 해도 같으므로 그 날짜의 대사를 접는다. 메시지는 우리가 쓴 문장뿐이다. */
class PaymentSettlementLimitException(message: String) : RuntimeException(message)

/**
 * 정산 대사 결과를 주인에게 알린다 — **날짜당 한 번**(불일치가 몇 줄이든 하나로 접는다). 결제사 id · 날짜 · 줄 수만 싣는다(금액 · 계정 · 결제 키는 싣지 않는다 — 로그에 있다).
 * `alert` 모듈이 있으면 `OwnerAlerts`, 없으면 알리지 않는다(기록 줄과 로그에는 남는다).
 */
interface PaymentSettlementAlert {
    /** 그 날짜의 장부와 정산 내역이 [count] 줄 맞지 않는다. */
    fun mismatched(providerId: String, date: LocalDate, count: Int)

    /** 그 날짜의 정산 내역을 끝내 읽지 못했다(재시도 상한 · 호출 상한) — 그날은 대사가 없다. */
    fun failed(providerId: String, date: LocalDate)

    companion object {
        val NONE: PaymentSettlementAlert = object : PaymentSettlementAlert {
            override fun mismatched(providerId: String, date: LocalDate, count: Int) {}

            override fun failed(providerId: String, date: LocalDate) {}
        }
    }
}

/** 결제사 · 날짜마다 한 줄(`payment_settlement_runs`) — 그 날짜의 대사 작업을 한 번만 걸게 하는 자리이고, 끝나면 불일치 줄 수를 남긴다. */
data class PaymentSettlementRun(
    val provider: String,
    val date: LocalDate,
    /** 맞춰 본 불일치 줄 수. 아직 못 맞췄으면 null. */
    val mismatches: Int?,
    val checkedAt: Instant?,
    val createdAt: Instant,
)
