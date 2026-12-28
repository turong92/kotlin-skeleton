package dev.sumin.skeleton.payment

import org.slf4j.LoggerFactory

/**
 * 지급(스펙 §6.2 ④) — 「결제됨」 커밋과 **떼어 놓은** 걸음. 주문 줄 락 안에서 `fulfilled_at` 이 비었을 때만 [PaymentOrderListener.onPaid] 를 부르므로
 * 같은 DB 를 쓰는 지급은 정확히 한 번이다. **지급 전에 전액 환불된 주문(`REFUNDED`)은 지급하지 않는다.** 리스너가 던지면 이 트랜잭션이 되돌려지고(`fulfilled_at` 은 빈 채) `PAID` 는 그대로다.
 */
class PaymentFulfillment(
    private val store: PaymentLedgerStore,
    private val listener: PaymentOrderListener,
    private val writer: PaymentLedgerWriter,
    /** 구독 주문이면 기간을 넘기는 고리(구독을 켠 조립에서만). 앱 리스너보다 먼저, 같은 주문 줄 락 안에서 돈다. */
    private val subscriptions: SubscriptionLifecycle? = null,
    /** 주문에 붙은 할인(쿠폰)을 쓴 것으로 굳히는 고리(할인 수단이 붙은 조립에서만) - 앱 리스너보다 먼저, 같은 주문 줄 락 안에서 돈다. */
    private val discounts: PaymentDiscounts? = null,
    /** 결제 뒤 다시 조회를 거는 고리(`paid-recheck`) - 지급과 같은 트랜잭션이라 주문마다 한 번만 걸린다. 대상이 아니면 아무것도 하지 않는다. */
    private val paidRecheck: PaidRecheckTaskHandler? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 이번에 리스너를 불렀으면 true. 리스너가 던지면 그대로 던진다. 지급할 것이 없으면(미결제 · 이미 지급) false. */
    fun fulfil(orderId: String): Boolean =
        store.inTransaction { tx ->
            val order = tx.lockOrder(orderId) ?: return@inTransaction false
            if (!order.status.isPaidFamily || order.fulfilledAt != null) return@inTransaction false
            // 지급 전에 전액 환불된 주문은 지급하지 않는다 — 돌려준 돈의 물건을 내주지 않는다. `fulfilled_at` 은 비어 있는 채(물건이 나간 적 없다)이고,
            // 앱은 그래도 `onRefunded` 를 받는다(지급한 적이 없으면 되돌릴 것이 없다 — 앱의 회수는 "있으면 되돌린다"로 쓴다)
            if (order.status == PaymentOrderStatus.REFUNDED) return@inTransaction false
            // 할인은 앱 리스너보다 먼저 굳힌다 - 리스너가 던지면 이 트랜잭션과 함께 되돌려지고 재시도가 한 번 더 굳힌다. 늦은 PAID 라 쿠폰을 다른 주문이 쥐었으면 충돌(검토 표시, 지급은 그대로)
            val discountConflict = discounts?.confirm(tx, orderId) == true
            if (order.originType == PaymentOriginType.SUBSCRIPTION) subscriptions?.onOrderPaid(tx, order)
            listener.onPaid(order)
            // 구독 고리가 주문 줄에 「확인 필요」를 찍었을 수 있다 — 낡은 값으로 덮지 않게 다시 읽는다
            val fulfilled = writer.touch(tx, checkNotNull(tx.lockOrder(orderId)), PaymentEventType.FULFILLED, PaymentActor.SYSTEM) { it.copy(fulfilledAt = writer.now()) }
            paidRecheck?.schedule(fulfilled)
            if (discountConflict) {
                // 낡은 지급 표시(이 지급이 방금 성공해 푼다)는 덮어쓴다. 돈 쪽 이유가 이미 찍혀 있으면 그 표시는 두되 충돌은 이력에 남긴다 - 운영자가 놓치지 않게
                if (fulfilled.reviewReason == null || fulfilled.reviewReason == PaymentReviewReason.FULFILMENT_UNRESOLVED) {
                    writer.touch(tx, fulfilled, PaymentEventType.REVIEW_FLAGGED, PaymentActor.SYSTEM, null, PaymentReviewReason.DISCOUNT_CONFLICT.name) { it.copy(reviewReason = PaymentReviewReason.DISCOUNT_CONFLICT) }
                } else {
                    tx.appendEvent(writer.event(orderId, PaymentEventType.REVIEW_FLAGGED, PaymentActor.SYSTEM, null, PaymentReviewReason.DISCOUNT_CONFLICT.name, fulfilled.status, fulfilled.status))
                }
                return@inTransaction true
            }
            // 다른 길로(작업이 죽은 뒤 요청 스레드 · 사람의 맞추기가 다시 넣은 작업) 지급이 성공하면 낡은 지급 표시는 그 자리에서 푼다. 돈 이유는 건드리지 않는다
            if (fulfilled.reviewReason == PaymentReviewReason.FULFILMENT_UNRESOLVED) {
                writer.touch(tx, fulfilled, PaymentEventType.CONVERGED, PaymentActor.SYSTEM, null, "FULFILMENT_UNRESOLVED_CLEARED") { it.copy(reviewReason = null) }
            }
            true
        }

    /** 던지지 않는다 — 요청 스레드가 확정 직후 한 번 시도한다. 실패하면 false 이고 지급 작업이 재시도한다. */
    fun tryFulfil(orderId: String): Boolean =
        try {
            fulfil(orderId)
        } catch (e: Exception) {
            log.warn("payment fulfilment failed order={} exception={}; the fulfil task will retry", orderId, e.javaClass.simpleName)
            false
        }
}
