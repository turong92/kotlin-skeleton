package dev.sumin.skeleton.payment

import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

/** 수수료 줄이 결제의 것인가 환불(취소 · 조정)의 것인가. */
enum class PaymentFeeLineKind { PAYMENT, REFUND }

/**
 * 결제사가 말한 정산 한 줄의 수수료(`payment_fee_lines`) — 기본 키 ([provider], [lineKey]), 같은 줄을 다시 받으면 덮는다(멱등).
 * 장부 주문 줄은 고치지 않고 사실을 더할 뿐이다. 계정 id 는 담지 않는다(주문 id 로 잇는다).
 */
data class PaymentFeeLine(
    val provider: String,
    /** 결제사의 줄 키 — 토스: 결제는 `paymentKey`, 취소는 `transactionKey`. */
    val lineKey: String,
    val orderId: String,
    /** 환불 줄만 — 그 장부 환불 id. */
    val refundId: String?,
    val kind: PaymentFeeLineKind,
    val currency: String,
    val amount: Long,
    /** 부호 그대로 — 되돌린 수수료는 음수. */
    val fee: Long,
    /** 결제사가 대신 낸 세금(판매 대행만, 토스 0). */
    val withheldTax: Long,
    /** 결제사가 말한 지급액. */
    val payout: Long,
    val payoutDate: LocalDate?,
    val recordedAt: Instant,
)

/**
 * 수수료를 장부에 적는 길을 가진 결제사 id — 「줄이 있으면 안다」로 짐작하지 않고 명시한다. 여기 없는 결제사의 주문은 「수수료를 알려 주지 않는 결제사」다.
 * 정산 대사로 적는 결제사([PaymentSettlementSource.reportsFees])는 대사가 켜져 있을 때만, 웹훅 사건이 수수료를 싣는 결제사([PaymentPushGateway.reportsFees], Paddle)는 늘 든다.
 */
class PaymentFeeSources(val providerIds: Set<String>) {
    companion object {
        fun of(settlementSources: List<PaymentSettlementSource>, properties: PaymentProperties, pushGateways: List<PaymentPushGateway> = emptyList()): PaymentFeeSources =
            PaymentFeeSources(
                (if (properties.settlementReconcile.enabled) settlementSources.filter { it.reportsFees }.map { it.providerId }.toSet() else emptySet()) +
                    pushGateways.filter { it.reportsFees }.map { it.providerId.trim().lowercase() },
            )
    }
}

/** 웹훅이 수수료를 실어 준 결제 하나의 수수료 줄 — 줄 키 = 결제사 거래 id. 수수료 · 우리 몫 중 하나라도 모르면 null(추정하지 않는다). */
internal fun pushedPaymentFeeLine(provider: String, order: PaymentOrder, event: PushedPayment, at: Instant): PaymentFeeLine? {
    val fee = event.fee ?: return null
    val earnings = event.earnings ?: return null
    return PaymentFeeLine(
        provider, event.providerPaymentId, order.id, refundId = null, PaymentFeeLineKind.PAYMENT, event.total.normalizedCurrency,
        amount = event.total.amount, fee = fee, withheldTax = event.tax ?: 0, payout = earnings, payoutDate = null, recordedAt = at,
    )
}

/**
 * 웹훅이 수수료를 실어 준 환불(환불 · 차지백) 하나의 수수료 줄 — 줄 키 = 결제사 환불 번호. 결제사는 조정의 크기를 양수로 말하므로
 * 되돌린 수수료 · 세금 · 지급액을 음수로 적는다(금액은 토스 취소 줄처럼 양수). 문서에 부호가 없어 결제사가 음수로 줘도 `-abs` 로 고정한다.
 * 수수료 · 우리 몫 중 하나라도 모르면 null.
 */
internal fun pushedRefundFeeLine(provider: String, refund: PaymentRefund, event: PushedRefund, at: Instant): PaymentFeeLine? {
    val fee = event.fee ?: return null
    val earnings = event.earnings ?: return null
    val key = refund.providerRefundId ?: return null
    return PaymentFeeLine(
        provider, key, refund.orderId, refund.id, PaymentFeeLineKind.REFUND, event.amount.normalizedCurrency,
        amount = event.amount.amount, fee = -abs(fee), withheldTax = -abs(event.tax ?: 0), payout = -abs(earnings), payoutDate = null, recordedAt = at,
    )
}

/**
 * 대사에서 맞은 줄의 수수료 줄 — 순수 함수. [mismatches] 에 든 결제 키의 줄은 적지 않는다. 수수료 · 지급액 중 하나라도 모르는 줄도 적지 않는다(추정하지 않는다).
 * - 결제: 그날 안의 결제 줄을 결제 키마다 합친다(금액 · 수수료 · 지급액). 줄 키 = 결제 키.
 * - 취소: 그날 안의 취소 줄마다, 장부의 그날 `SUCCEEDED` 환불 중 `providerRefundId` 가 그 줄의 [SettlementTransaction.transactionKey] 인 것에 잇는다. 못 이으면 적지 않는다.
 * - 같은 날 결제 · 전액 취소(결제 줄 없이 취소 줄만): 취소 줄이 모두 환불 수수료 줄이 됐고 합이 결제 금액 전부면 결제 줄을 적는다 —
 *   수수료 = −(되돌린 수수료의 합), 지급액 = 결제 금액 − 수수료.
 */
fun settledFeeLines(
    provider: String,
    from: Instant,
    until: Instant,
    transactions: List<SettlementTransaction>,
    orders: List<PaymentOrder>,
    refunds: List<PaymentRefund>,
    mismatches: List<SettlementMismatch>,
    at: Instant,
): List<PaymentFeeLine> {
    fun inDay(t: SettlementTransaction) = t.occurredAt >= from && t.occurredAt < until
    val paymentMismatch = mismatches.filter { it.kind != SettlementMismatchKind.CANCEL_MISMATCH }.mapNotNull { it.providerPaymentId }.toSet()
    val cancelMismatch = mismatches.filter { it.kind == SettlementMismatchKind.CANCEL_MISMATCH }.mapNotNull { it.providerPaymentId }.toSet()
    val ordersByKey = orders.filter { it.providerPaymentId != null }.associateBy { it.providerPaymentId!! }
    val ordersById = orders.associateBy { it.id }
    val lines = mutableListOf<PaymentFeeLine>()

    transactions.filter { it.kind == SettlementTransactionKind.PAYMENT && inDay(it) }.groupBy { it.providerPaymentId }.forEach { (key, group) ->
        if (key in paymentMismatch || group.any { it.fee == null || it.payout == null }) return@forEach
        val order = ordersByKey[key] ?: group.firstNotNullOfOrNull { it.orderId }?.let { ordersById[it] }?.takeIf { it.providerPaymentId == null } ?: return@forEach
        lines += PaymentFeeLine(
            provider, key, order.id, refundId = null, PaymentFeeLineKind.PAYMENT, order.amount.normalizedCurrency,
            amount = group.sumOf { it.amount }, fee = group.sumOf { it.fee!! }, withheldTax = 0, payout = group.sumOf { it.payout!! },
            payoutDate = group.firstNotNullOfOrNull { it.payoutDate }, recordedAt = at,
        )
    }

    val refundsByProviderId = refunds.filter { it.status == PaymentRefundStatus.SUCCEEDED && it.providerRefundId != null }.associateBy { it.providerRefundId!! }
    transactions.filter { it.kind == SettlementTransactionKind.CANCEL && inDay(it) }.forEach { line ->
        val transactionKey = line.transactionKey ?: return@forEach
        if (line.providerPaymentId in cancelMismatch || line.fee == null || line.payout == null) return@forEach
        val refund = refundsByProviderId[transactionKey] ?: return@forEach
        lines += PaymentFeeLine(
            provider, transactionKey, refund.orderId, refund.id, PaymentFeeLineKind.REFUND, refund.amount.normalizedCurrency,
            amount = line.amount, fee = line.fee, withheldTax = 0, payout = line.payout, payoutDate = line.payoutDate, recordedAt = at,
        )
    }

    // 같은 날 결제 · 전액 취소: 결제사는 취소 줄만 보낸다 — 결제 줄이 끝내 없으니 취소 줄이 말한 값으로 결제 줄을 적는다.
    // 그날 결제한 주문이고, 결제 줄이 하나도 없고, 그날 취소 줄이 모두 환불 수수료 줄이 됐고 그 합이 결제 금액 전부이며 어느 취소 줄 수수료도 양수가 아닐 때만.
    // 결제 수수료 = 되돌린 수수료의 합(부호 반대, 되돌린 게 없으면 0), 지급액 = 결제 금액 − 수수료 — 결제사가 말한 값의 산수다.
    val paymentKeys = transactions.filter { it.kind == SettlementTransactionKind.PAYMENT }.map { it.providerPaymentId }.toSet()
    val refundLinesByOrder = lines.filter { it.kind == PaymentFeeLineKind.REFUND }.groupBy { it.orderId }
    orders.filter { it.paidAt != null && it.paidAt >= from && it.paidAt < until && it.providerPaymentId != null }.forEach { order ->
        val key = order.providerPaymentId!!
        if (key in paymentKeys || key in paymentMismatch || key in cancelMismatch) return@forEach
        val cancels = transactions.filter { it.kind == SettlementTransactionKind.CANCEL && inDay(it) && it.providerPaymentId == key }
        val written = refundLinesByOrder[order.id].orEmpty()
        val paid = order.paidAmount ?: order.amount.amount
        if (cancels.isEmpty() || written.size != cancels.size || written.sumOf { it.amount } != paid) return@forEach
        // 취소에 수수료를 더 낸 줄(양수)이 있으면 결제 수수료가 음수가 된다 — 지어내지 않고 「모름」으로 둔다
        if (!written.all { it.fee <= 0 }) return@forEach
        val fee = -written.sumOf { it.fee }
        lines += PaymentFeeLine(
            provider, key, order.id, refundId = null, PaymentFeeLineKind.PAYMENT, order.amount.normalizedCurrency,
            amount = paid, fee = fee, withheldTax = 0, payout = paid - fee, payoutDate = null, recordedAt = at,
        )
    }
    return lines
}
