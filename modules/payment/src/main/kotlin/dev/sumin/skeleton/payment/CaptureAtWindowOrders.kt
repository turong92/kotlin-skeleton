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
     * 조회 능력이 없는 결제사면 표시 없이 [PaymentOrderNotPayableException](묻지 못하니 다시 열 수 없고, 표시는 풀 길이 없다).
     * 묻지 못하면(결제사 빈 없음 · 조회 실패) 돈이 잡혀 있을 수 있다 — 닫힌 줄에 `CONFIRM_UNRESOLVED` 를 표시하고(사람이 본다) [PaymentUnavailableException](503, 「모름 — 다시 보내도 안전」).
     * 요청 검증(금액 · 결제 키 모양 · 한 결제 키는 한 주문)은 일반 승인과 같다.
     */
    fun reopenIfPaid(order: PaymentOrder, providerPaymentId: String, amount: PaymentAmount): PaymentOrder {
        if (!amount.sameAs(order.amount)) throw PaymentAmountMismatchException()
        if (order.providerPaymentId != null && order.providerPaymentId != providerPaymentId) throw PaymentOrderNotPayableException()
        // 모양이 틀린 키는 묻기 전에 거절한다(일반 승인의 선점 전 검사와 같다) - 결제사가 400 을 예외로 던지면 아래에서 닫힌 줄에 표시가 붙는다
        if (confirmGateway(order)?.acceptsPaymentKey(providerPaymentId) == false) {
            throw dev.sumin.skeleton.common.FieldValidationException("providerPaymentId", "Pattern", "providerPaymentId is not in a form the payment provider accepts")
        }
        // 다른 주문에 붙은 결제 키는 묻지도 않는다 - 한 결제 키가 두 주문에 붙지 못한다
        if (store.findOrderByProviderPayment(order.provider, providerPaymentId)?.let { it.id != order.id } == true) throw PaymentOrderNotPayableException()
        val gateway = lookupGateway(order) ?: run {
            // 조회 능력이 없는 결제사는 묻지 못하니 다시 열 수도 없다 - 표시하면 풀 길이 없어 표시 없이 거절(운영자는 기록 · 손 마감 경로로)
            if (lacksLookup(order)) throw PaymentOrderNotPayableException()
            // 다른 모드의 키는 지금 모드의 돈이 아니다 - 원래처럼 거절. 결제사 빈이 없으면 돈이 잡혀 있을 수 있다 - 표시 뒤 503
            val current = confirmGateway(order)?.mode
            if (current != null && current != order.providerMode) throw PaymentOrderNotPayableException()
            markUnresolved(order, current ?: order.providerMode)
            throw PaymentUnavailableException()
        }
        val snapshot = try {
            gateway.lookup(PaymentLookupQuery(providerPaymentId = providerPaymentId, orderId = order.id))
        } catch (e: Exception) {
            log.warn("provider lookup failed for a late confirm on closed order={} exception={}", order.id, e.javaClass.simpleName)
            markUnresolved(order, gateway.mode)
            throw PaymentUnavailableException()
        } ?: throw PaymentOrderNotPayableException()
        val after = convergeIfPaid(order, snapshot, gateway.mode)
        // 경합으로 먼저 다시 열린 줄에 다른 결제 키가 왔으면 일반 승인처럼 409
        if (!after.status.isPaidFamily || after.providerPaymentId != providerPaymentId) throw PaymentOrderNotPayableException()
        log.warn("a closed capture-at-window order was paid at the provider and reopened order={}", after.id)
        return after
    }

    private fun convergeIfPaid(order: PaymentOrder, snapshot: PaymentSnapshot, mode: PaymentMode): PaymentOrder {
        if (snapshot.status != ProviderPaymentStatus.PAID && snapshot.status != ProviderPaymentStatus.PARTIALLY_REFUNDED) return order
        return store.inTransaction { tx ->
            val locked = tx.lockOrder(order.id) ?: return@inTransaction order
            // `PENDING` 이거나 닫힌 줄만 - 이미 `PAID` 계열 · `CONFIRMING` 은 그대로(지급은 한 번)
            if (locked.status != PaymentOrderStatus.PENDING && !locked.status.isClosed) return@inTransaction locked
            // 결제사 답이 이 주문의 것인지 락 안에서 다시 본다 - 다른 주문이 가진 결제 키거나, 줄에 키가 없는데 답이 이 주문을 가리키지 않으면 맞추지 않는다
            // (맞추면 유일 제약 위반 500 · 메모리 저장소는 두 번 지급, 아니면 닫힌 줄에 사용자가 원할 때마다 `ORDER_MISMATCH` 경보)
            val owner = tx.findOrderByProviderPayment(order.provider, snapshot.providerPaymentId)
            if (owner != null && owner.id != locked.id) return@inTransaction locked
            if (locked.providerPaymentId == null && snapshot.orderId != locked.id) return@inTransaction locked
            convergence.converge(tx, locked, snapshot, ConvergeContext(mode, ConvergeSource.RECONCILE, PaymentActor.USER, order.accountId)).order
        }
    }

    /** 묻지 못한 늦은 승인 - 닫힌 줄에 `CONFIRM_UNRESOLVED` 를 단다(사람이 결제사 화면을 본다, 「결제사와 맞추기」가 푼다). */
    private fun markUnresolved(order: PaymentOrder, mode: PaymentMode) {
        store.inTransaction { tx ->
            val locked = tx.lockOrder(order.id) ?: return@inTransaction
            if (locked.status.isClosed) {
                convergence.flagReview(tx, locked, PaymentReviewReason.CONFIRM_UNRESOLVED, ConvergeContext(mode, ConvergeSource.RECONCILE, PaymentActor.USER, order.accountId))
            }
        }
    }

    /** 결제 키 모양 검사용 -승인 능력이 없거나 결제사 빈이 없으면 null(검사 없이 조회 쪽 판단에 맡긴다). */
    private fun confirmGateway(order: PaymentOrder): PaymentConfirmGateway? =
        try {
            router.gateway(order.provider, PaymentConfirmGateway::class)
        } catch (_: Exception) {
            null
        }

    /** 결제사 빈은 있는데 조회 능력이 없다. */
    private fun lacksLookup(order: PaymentOrder): Boolean =
        try {
            router.gateway(order.provider, PaymentLookupGateway::class)
            false
        } catch (_: PaymentCapabilityUnsupportedException) {
            true
        } catch (_: Exception) {
            false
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
