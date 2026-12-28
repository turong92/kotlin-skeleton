package dev.sumin.skeleton.payment

import org.slf4j.LoggerFactory

/**
 * 창 마감 결제사([PaymentProperties.capturesAtWindowProviders])의 주문을 **묻기만 해서** 맞추는 두 길 — [PaymentOrders] 가 쓴다.
 * 결제사 호출은 락 · 트랜잭션 밖, 맞추기는 락 안에서 줄을 다시 읽고 [PaymentConvergence.converge] 로 한다(닫힌 줄이면 `REOPENED_PAID`).
 * 돈을 움직이는 호출(승인)은 하지 않는다 — 결제창이 끝나는 순간 결제사가 이미 돈을 잡았다.
 */
internal class CaptureAtWindowOrders(
    private val store: PaymentLedgerStore,
    private val router: PaymentProviderRouter,
    private val convergence: PaymentConvergence,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 「그만둠」 대신: 주문 번호로 한 번 묻고 결제사가 받았으면 맞춘 줄, 아니면(진행 중 · 결제 없음 · 묻지 못함 · 모드가 다름) 주문 그대로. */
    fun payIfTaken(order: PaymentOrder): PaymentOrder {
        val gateway = lookupGateway(order) ?: return order
        if (!gateway.answersByOrderId) return order
        val snapshot = ask(order, gateway, PaymentLookupQuery(providerPaymentId = null, orderId = order.id)) ?: return order
        return convergeIfPaid(order, snapshot, gateway.mode)
    }

    /**
     * 닫힌 주문(`FAILED` · `EXPIRED` · `CANCELED`)의 늦은 승인 요청: 결제 키로 묻고 결제됐으면 다시 연 줄. 결제가 없거나 아직이면 [PaymentOrderNotPayableException](닫힌 주문의 원래 답).
     * 묻지 못하면 돈이 잡혀 있을 수 있다 — 닫힌 줄에 `CONFIRM_UNRESOLVED` 를 표시하고(사람이 본다) 줄을 돌려준다. 요청 검증(금액 · 결제 키)은 일반 승인과 같다.
     */
    fun reopenIfPaid(order: PaymentOrder, providerPaymentId: String, amount: PaymentAmount): PaymentOrder {
        if (!amount.sameAs(order.amount)) throw PaymentAmountMismatchException()
        if (order.providerPaymentId != null && order.providerPaymentId != providerPaymentId) throw PaymentOrderNotPayableException()
        val gateway = lookupGateway(order) ?: throw PaymentOrderNotPayableException()
        val snapshot = try {
            gateway.lookup(PaymentLookupQuery(providerPaymentId = providerPaymentId, orderId = order.id))
        } catch (e: Exception) {
            log.warn("provider lookup failed for a late confirm on closed order={} exception={}", order.id, e.javaClass.simpleName)
            return store.inTransaction { tx ->
                val locked = tx.lockOrder(order.id) ?: return@inTransaction order
                if (!locked.status.isClosed) locked
                else convergence.flagReview(tx, locked, PaymentReviewReason.CONFIRM_UNRESOLVED, ConvergeContext(gateway.mode, ConvergeSource.RECONCILE, PaymentActor.USER, order.accountId)).order
            }
        } ?: throw PaymentOrderNotPayableException()
        val after = convergeIfPaid(order, snapshot, gateway.mode)
        if (!after.status.isPaidFamily) throw PaymentOrderNotPayableException()
        log.warn("a closed capture-at-window order was paid at the provider and reopened order={}", after.id)
        return after
    }

    private fun convergeIfPaid(order: PaymentOrder, snapshot: PaymentSnapshot, mode: PaymentMode): PaymentOrder {
        if (snapshot.status != ProviderPaymentStatus.PAID && snapshot.status != ProviderPaymentStatus.PARTIALLY_REFUNDED) return order
        return store.inTransaction { tx ->
            val locked = tx.lockOrder(order.id) ?: return@inTransaction order
            // `PENDING` 이거나 닫힌 줄만 - 이미 `PAID` 계열 · `CONFIRMING` 은 그대로(지급은 한 번)
            if (locked.status != PaymentOrderStatus.PENDING && !locked.status.isClosed) locked
            else convergence.converge(tx, locked, snapshot, ConvergeContext(mode, ConvergeSource.RECONCILE, PaymentActor.USER, order.accountId)).order
        }
    }

    /** 결제사 빈이 없거나 조회 능력이 없거나 모드가 다르면 null — 다른 모드 키로는 물을 수 없다. */
    private fun lookupGateway(order: PaymentOrder): PaymentLookupGateway? {
        val gateway = try {
            router.gateway(order.provider, PaymentLookupGateway::class)
        } catch (e: Exception) {
            log.warn("cannot ask the provider about capture-at-window order={} exception={}", order.id, e.javaClass.simpleName)
            return null
        }
        return gateway.takeIf { it.mode == order.providerMode }
    }

    private fun ask(order: PaymentOrder, gateway: PaymentLookupGateway, query: PaymentLookupQuery): PaymentSnapshot? =
        try {
            gateway.lookup(query)
        } catch (e: Exception) {
            log.warn("provider lookup failed for capture-at-window order={} exception={}", order.id, e.javaClass.simpleName)
            null
        }
}
