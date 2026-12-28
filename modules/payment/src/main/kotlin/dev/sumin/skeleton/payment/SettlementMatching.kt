package dev.sumin.skeleton.payment

import java.time.Instant

/** 정산 내역과 장부가 맞지 않는 종류. */
enum class SettlementMismatchKind {
    /** 결제사엔 그날 승인이 있는데 장부엔 결제된 주문이 없다. */
    MISSING_IN_LEDGER,

    /** 장부엔 그날 결제된 주문이 있는데 결제사 정산 내역엔 승인이 없다. */
    MISSING_AT_PROVIDER,

    /** 승인 금액 · 통화가 장부와 다르다. */
    AMOUNT_MISMATCH,

    /** 그날 결제사 취소 합계와 장부의 완료된 환불 합계가 다르다(결제 한 건 단위). */
    CANCEL_MISMATCH,
}

/** 불일치 한 줄 — 로그에 남기는 칸만(금액 · 계정은 싣지 않는다). */
data class SettlementMismatch(val kind: SettlementMismatchKind, val orderId: String?, val providerPaymentId: String?)

/**
 * 하루 `[from, until)` 의 정산 내역과 장부를 맞춘다 — 순수 함수(읽기만, 장부를 고치지 않는다).
 *
 * - [transactions] 는 그날 앞뒤 하루까지 읽은 줄이다(결제사의 정산 날짜가 승인 날짜와 하루 어긋날 수 있다). 판정은 [SettlementTransaction.occurredAt] 이 그날 안인 줄만 하되,
 *   「결제사엔 없음」은 읽은 줄 전부에서 찾는다.
 * - [orders] 도 그날 앞뒤 하루까지 결제된 주문이다(승인 시각과 장부의 `paid_at` 이 자정을 사이에 두고 갈릴 수 있다). 「장부엔 없음」은 이 전부에서 찾고,
 *   「결제사엔 없음」은 `paid_at` 이 그날 안이고 결제사가 정산하는 주문만 본다(`settlement` 이 결제사가 아닌 주문은 정산 내역에 없다).
 * - 취소는 결제 한 건마다 그날 취소 합계 ↔ 그날 `completed_at` 인 `SUCCEEDED` 환불 합계([refunds], [refundOrders] 는 그 환불의 주문). 자정 근처의 취소는
 *   결제사 시각과 장부 시각이 다른 날로 갈려 이틀 연달아 불일치로 보일 수 있다 — 고치지 않고 알리기만 하므로 운영자가 「결제사와 맞추기」로 확인한다.
 *   장부가 뒤늦게 되살린 환불 줄(결제사 콘솔 취소를 맞추기로 들인 줄)도 `completed_at` 이 되살린 시각이라, 결제사 취소일과 되살린 날 두 날짜 모두 불일치로 보인다
 *   (그 주문엔 이미 `REFUND_MISMATCH` 표시가 있다).
 */
fun matchSettlement(
    from: Instant,
    until: Instant,
    transactions: List<SettlementTransaction>,
    orders: List<PaymentOrder>,
    refunds: List<PaymentRefund>,
    refundOrders: Map<String, PaymentOrder>,
): List<SettlementMismatch> {
    fun inDay(at: Instant?) = at != null && at >= from && at < until
    val mismatches = mutableListOf<SettlementMismatch>()
    val payments = transactions.filter { it.kind == SettlementTransactionKind.PAYMENT }
    val ordersByKey = orders.filter { it.providerPaymentId != null }.associateBy { it.providerPaymentId!! }
    val ordersById = orders.associateBy { it.id }

    // 한 결제가 결제 줄 여럿으로 올 수 있다 — 키마다 합친 뒤 비교한다.
    // 주문 번호로 짝짓는 것은 장부 주문에 결제 키가 없을 때만 — 키가 있는데 다른 키로 온 승인은 「장부엔 없음」으로 남긴다(이상 신호)
    payments.filter { inDay(it.occurredAt) }.groupBy { it.providerPaymentId }.forEach { (key, lines) ->
        val orderId = lines.firstNotNullOfOrNull { it.orderId }
        val order = ordersByKey[key] ?: orderId?.let { ordersById[it] }?.takeIf { it.providerPaymentId == null }
        if (order == null) {
            mismatches += SettlementMismatch(SettlementMismatchKind.MISSING_IN_LEDGER, orderId, key)
        } else if ((order.paidAmount ?: order.amount.amount) != lines.sumOf { it.amount } || lines.any { order.amount.normalizedCurrency != it.currency.trim().uppercase() }) {
            mismatches += SettlementMismatch(SettlementMismatchKind.AMOUNT_MISMATCH, order.id, key)
        }
    }

    // 결제사가 아는 결제 = 결제 줄과 취소 줄 모두 — 같은 날 결제 · 전액 취소된 결제는 정산 내역에 취소 줄 하나로만 나온다(토스 응답 예시)
    val paidKeys = transactions.map { it.providerPaymentId }.toSet()
    val paidOrderIds = transactions.mapNotNull { it.orderId }.toSet()
    orders.filter { inDay(it.paidAt) && !it.settlement.isOffProvider }
        .filterNot { it.providerPaymentId in paidKeys || it.id in paidOrderIds }
        .forEach { mismatches += SettlementMismatch(SettlementMismatchKind.MISSING_AT_PROVIDER, it.id, it.providerPaymentId) }

    val providerCancels = transactions.filter { it.kind == SettlementTransactionKind.CANCEL && inDay(it.occurredAt) }
        .groupBy { it.providerPaymentId }.mapValues { (_, lines) -> lines.sumOf { it.amount } }
    val ledgerRefunds = refunds.filter { inDay(it.completedAt) }
        .mapNotNull { refund -> refundOrders[refund.orderId]?.takeUnless { it.settlement.isOffProvider }?.let { it to refund.amount.amount } }
        .groupBy({ it.first }, { it.second })
    val ledgerCancels = ledgerRefunds.entries.associate { (order, amounts) -> (order.providerPaymentId ?: "order:${order.id}") to amounts.sum() }
    val orderOfKey = ledgerRefunds.keys.associateBy { it.providerPaymentId ?: "order:${it.id}" }
    (providerCancels.keys + ledgerCancels.keys).filter { (providerCancels[it] ?: 0L) != (ledgerCancels[it] ?: 0L) }.forEach { key ->
        val orderId = orderOfKey[key]?.id ?: ordersByKey[key]?.id
        mismatches += SettlementMismatch(SettlementMismatchKind.CANCEL_MISMATCH, orderId, key.takeUnless { it.startsWith("order:") })
    }
    return mismatches
}
