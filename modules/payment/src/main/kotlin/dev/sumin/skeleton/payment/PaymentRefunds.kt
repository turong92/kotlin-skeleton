package dev.sumin.skeleton.payment

import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.id.SortableIds
import org.slf4j.LoggerFactory

/**
 * 환불(스펙 §6.4) — **본인은 요청만, 돈을 움직이는 것은 운영자.** 모든 전이는 주문 줄을 잠그고 환불 줄을 다시 읽은 뒤 판단한다(락 순서: 주문 → 환불, 한 트랜잭션 한 주문).
 * 결제사 호출은 락 · 트랜잭션 밖이다: **환불 전 확인(조회 → 맞추기) → 선점(`PENDING`, 커밋) → 호출 → 확정(커밋)**. 모름이면 **다시 보내지 않고** 조회 작업이 정산한다.
 * 환불 전 확인이 실패하면 환불을 보내지 않는다([PaymentRefundNotSentException]) — 다시 누른 환불은 새 줄 · 새 멱등 키다.
 *
 * 남의 주문 · 없는 주문은 [PaymentOrderNotFoundException], 남의 환불 · 없는 환불은 [PaymentRefundNotFoundException] 이다.
 * 결제사를 부르는 입구([refund] · [approve] · [sync])는 **바깥 트랜잭션 안에서 부르면 던진다**([IllegalStateException]).
 */
class PaymentRefunds(
    private val store: PaymentLedgerStore,
    tasks: PaymentTasks,
    private val router: PaymentProviderRouter,
    private val convergence: PaymentConvergence,
    private val applier: PaymentRefundApplier,
    private val writer: PaymentLedgerWriter,
    private val properties: PaymentProperties,
    ids: SortableIds = SortableIds.system,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lines = RefundLines(writer, tasks, ids)
    private val settlement = RefundSettlement(convergence, writer, tasks)
    private val enqueue = tasks
    private val supply = SupplyWork(tasks)

    // --- 본인 ---

    /** 환불을 **요청**한다 — 돈은 움직이지 않는다. 같은 `Idempotency-Key` 로 다시 오면 앞선 줄을 그대로 돌려준다. [amount] 가 null 이면 남은 전액. */
    fun request(accountId: String, orderId: String, reasonCode: String, amount: Long?, key: IdempotencyKey): RequestedRefund {
        if (!properties.refund.requestsEnabled) throw PaymentRefundNotAllowedException()
        val reason = reasonOf(reasonCode, forOperator = false)
        requirePositive(amount)
        val dedupe = PaymentOrderIds.dedupeKey(accountId, key)
        store.findRefundByDedupeKey(dedupe)?.let { return RequestedRefund(replayed(it, orderId, reason, amount, PaymentRefundOrigin.USER), true) }
        return store.inTransaction { tx ->
            val order = tx.lockOrder(orderId)?.takeIf { it.accountId == accountId } ?: throw PaymentOrderNotFoundException()
            tx.findRefundByDedupeKey(dedupe)?.let { return@inTransaction RequestedRefund(replayed(it, orderId, reason, amount, PaymentRefundOrigin.USER), true) }
            requireMoneyPaid(order)
            val refunds = openable(order, tx.listRefunds(orderId))
            val value = amountFor(order, refunds, amount, excluding = null)
            val now = writer.now()
            val line = newLine(order, PaymentRefundStatus.REQUESTED, PaymentRefundOrigin.USER, value, reason, dedupe, accountId, now)
            val stored = writer.createRefund(tx, line, PaymentEventType.REFUND_REQUESTED, PaymentActor.USER, accountId)
            if (stored == null) {
                val winner = tx.findRefundByDedupeKey(dedupe) ?: throw PaymentRefundInProgressException()
                return@inTransaction RequestedRefund(replayed(winner, orderId, reason, amount, PaymentRefundOrigin.USER), true)
            }
            RequestedRefund(stored, false)
        }
    }

    /** 내 요청을 거둔다 — `REQUESTED` 일 때만. */
    fun withdraw(accountId: String, refundId: String): PaymentRefund {
        val orderId = store.findRefund(refundId)?.orderId ?: throw PaymentRefundNotFoundException()
        return store.inTransaction { tx ->
            tx.lockOrder(orderId)?.takeIf { it.accountId == accountId } ?: throw PaymentRefundNotFoundException()
            val refund = tx.lockRefund(refundId) ?: throw PaymentRefundNotFoundException()
            if (refund.status != PaymentRefundStatus.REQUESTED) throw PaymentRefundNotAllowedException()
            writer.transitionRefund(tx, refund, PaymentRefundStatus.WITHDRAWN, PaymentEventType.REFUND_WITHDRAWN, PaymentActor.USER, accountId) { it.copy(completedAt = writer.now()) }
        }
    }

    /** 내 주문의 환불 줄과 요약(`openRefundStatus` · `refundPending` · `refundableAmount`). */
    fun get(accountId: String, orderId: String): OrderRefunds {
        val order = store.findOrder(orderId)?.takeIf { it.accountId == accountId } ?: throw PaymentOrderNotFoundException()
        return view(order)
    }

    /** 운영자용: 계정과 상관없이 주문의 환불 줄과 요약. */
    fun view(orderId: String): OrderRefunds = view(store.findOrder(orderId) ?: throw PaymentOrderNotFoundException())

    fun view(order: PaymentOrder): OrderRefunds {
        val refunds = store.listRefunds(order.id)
        return OrderRefunds(order, refunds, PaymentRefundSummary.of(order, refunds), store.listOrderDiscounts(listOf(order.id)))
    }

    // --- 운영자 ---

    /** 요청을 거절한다 — `REQUESTED` 일 때만(이미 결정된 줄은 [PaymentRefundNotAllowedException]). */
    fun reject(operatorId: String, refundId: String): PaymentRefund {
        val orderId = store.findRefund(refundId)?.orderId ?: throw PaymentRefundNotFoundException()
        return store.inTransaction { tx ->
            tx.lockOrder(orderId) ?: throw PaymentRefundNotFoundException()
            val refund = tx.lockRefund(refundId) ?: throw PaymentRefundNotFoundException()
            if (refund.status != PaymentRefundStatus.REQUESTED) throw PaymentRefundNotAllowedException()
            writer.transitionRefund(tx, refund, PaymentRefundStatus.REJECTED, PaymentEventType.REFUND_REJECTED, PaymentActor.OPERATOR, operatorId) {
                it.copy(decidedBy = operatorId, completedAt = writer.now())
            }
        }
    }

    /**
     * 요청 없이 바로 환불한다(origin `OPERATOR`). 같은 `Idempotency-Key` 로 다시 오면 **그 환불 줄을 지금 상태 그대로**(거절돼 `FAILED` 여도) 돌려주고 결제사를 부르지 않는다.
     * 결과의 줄이 `SUCCEEDED` 면 끝, `PENDING` 이면 모름(조회 작업이 정산). 확정 거절은 [PaymentRefundDeclinedException].
     * [endSubscription] 이 false 면 이 환불이 구독 결제를 전액 환불로 만들어도 구독을 끝내지 않는다(줄에 남는다) - 같은 키에 다른 값은 [PaymentIdempotencyConflictException].
     */
    fun refund(
        operatorId: String, orderId: String, reasonCode: String, amount: Long?, key: IdempotencyKey, endSubscription: Boolean = true,
        expectedRefundable: Long? = null, customerId: String? = null,
    ): RefundOutcome {
        store.requireNoOpenTransaction("PaymentRefunds.refund")
        val reason = reasonOf(reasonCode, forOperator = true)
        requirePositive(amount)
        val seen = SeenView(expectedRefundable, customerId)
        return send(operatorId, PaymentRefundOrigin.OPERATOR, reason, orderId, amount, PaymentOrderIds.dedupeKey(operatorId, key), keepSubscription = !endSubscription, seen = seen)
    }

    /**
     * 운영자 화면이 본 주문 - [refundable] 은 본 「이 환불 전에 환불할 수 있는 금액」(`결제액 - 환불된 금액`; 줄의 `expectedRemaining`(환불 뒤 남을 금액)과 다르다),
     * [customerId] 는 본 주문의 계정 id. 둘 다 선택이다(안 보내면 보지 않는다).
     * 선점 락 안의(환불 전 확인이 맞춘 뒤의) 장부와 다르면 결제사를 부르지 않는다 — 옛 화면의 두 번째 환불이 조회 없는 결제사에서도 막힌다.
     */
    private class SeenView(val refundable: Long?, val customerId: String?) {
        fun require(order: PaymentOrder) {
            val stale = (customerId != null && customerId != order.accountId) || (refundable != null && refundable != RefundLines.baseOf(order) - order.refundedAmount)
            if (stale) throw PaymentRefundStaleViewException()
        }
    }

    /**
     * 구독 중도 해지의 환불 한 줄 — 본인이 누른 해지가 곧 결정이라 요청 없이 바로 보낸다(origin `USER`, 사유 [PaymentRefundReason.SUBSCRIPTION_CANCEL]).
     * [seed] 가 같으면 같은 줄이다(같은 주문의 같은 해지를 다시 불러도 결제사는 한 번만 부른다). 나머지는 [refund] 와 같다.
     */
    fun refundForSubscriptionCancel(accountId: String, orderId: String, amount: Long, seed: String): RefundOutcome {
        store.requireNoOpenTransaction("PaymentRefunds.refundForSubscriptionCancel")
        requirePositive(amount)
        val dedupe = PaymentOrderIds.dedupeKey(accountId, IdempotencyKey(seed))
        // 앞서 보낸 줄이 있으면 그 줄이 답이다 - 그 사이 주문의 환불 가능액이 달라져 금액이 달라졌어도 충돌이 아니다
        store.findRefundByDedupeKey(dedupe)?.let { return outcomeOf(it, replayed = true) }
        return send(accountId, PaymentRefundOrigin.USER, PaymentRefundReason.SUBSCRIPTION_CANCEL, orderId, amount, dedupe)
    }

    private fun send(
        operatorId: String, origin: PaymentRefundOrigin, reason: PaymentRefundReason, orderId: String, amount: Long?, dedupe: String, keepSubscription: Boolean = false,
        seen: SeenView? = null,
    ): RefundOutcome {
        store.findRefundByDedupeKey(dedupe)?.let { return outcomeOf(replayed(it, orderId, reason, amount, origin, keepSubscription), replayed = true) }
        val order0 = store.findOrder(orderId) ?: throw PaymentOrderNotFoundException()
        requireMoneyPaid(order0)
        val retriedByJob = reason == PaymentRefundReason.SUBSCRIPTION_CANCEL
        val gateways = precheck(order0, operatorId, retriedByJob)
        val claimed = store.inTransaction { tx ->
            val order = tx.lockOrder(orderId) ?: throw PaymentOrderNotFoundException()
            tx.findRefundByDedupeKey(dedupe)?.let { return@inTransaction Claimed(order, replayed(it, orderId, reason, amount, origin, keepSubscription), true) }
            val listed = tx.listRefunds(orderId)
            requireNoneLanded(gateways, listed, retriedByJob)
            val refunds = openable(order, listed)
            requireNoRefundMismatch(order, retriedByJob)
            requireMode(gateways, order)
            seen?.require(order)
            val value = amountFor(order, refunds, amount, excluding = null)
            val now = writer.now()
            val line = newLine(order, PaymentRefundStatus.PENDING, origin, value, reason, dedupe, operatorId, now)
                .copy(decidedBy = operatorId, expectedRemaining = RefundLines.baseOf(order) - order.refundedAmount - value, sentAt = now, keepSubscription = keepSubscription)
            val stored = writer.createRefund(tx, line, PaymentEventType.REFUND_SENT, PaymentActor.OPERATOR, operatorId)
            if (stored == null) {
                // 유니크가 무시했다: 같은 요청(dedupe_key)을 먼저, 그다음 열린 자리(open_key) 순서로 가른다
                val winner = tx.findRefundByDedupeKey(dedupe)
                if (winner != null) return@inTransaction Claimed(order, replayed(winner, orderId, reason, amount, origin, keepSubscription), true)
                throw PaymentRefundInProgressException()
            }
            enqueueSettle(stored)
            Claimed(order, stored, false)
        }
        if (claimed.replayed) return outcomeOf(claimed.refund, replayed = true)
        return execute(claimed.order, claimed.refund, gateways, operatorId)
    }

    /**
     * 본인의 요청을 승인해 실행한다. [amount] 가 없으면 요청 금액, 있으면 `0 < amount ≤ min(요청 금액, 환불 가능액)` — 넘으면 결제사를 부르지 않고 [PaymentRefundAmountExceededException].
     * 고친 금액이면 줄의 금액을 승인 금액으로 바꾸고 처음 요청한 금액은 [PaymentRefund.requestedAmount] 에 남긴다.
     * 이미 결정된 요청(동시 승인의 뒤쪽 포함)은 [PaymentRefundNotAllowedException]. [endSubscription] 은 [refund] 와 같다(승인에는 멱등 키가 없다 - 줄의 상태가 가드).
     */
    fun approve(operatorId: String, refundId: String, amount: Long? = null, endSubscription: Boolean = true): RefundOutcome {
        store.requireNoOpenTransaction("PaymentRefunds.approve")
        val refund0 = store.findRefund(refundId) ?: throw PaymentRefundNotFoundException()
        if (refund0.status != PaymentRefundStatus.REQUESTED) throw PaymentRefundNotAllowedException()
        val order0 = store.findOrder(refund0.orderId) ?: throw PaymentRefundNotFoundException()
        requireMoneyPaid(order0)
        val gateways = precheck(order0, operatorId, retriedByJob = false)
        val claimed = store.inTransaction { tx ->
            val order = tx.lockOrder(order0.id) ?: throw PaymentRefundNotFoundException()
            val refund = tx.lockRefund(refundId) ?: throw PaymentRefundNotFoundException()
            if (refund.status != PaymentRefundStatus.REQUESTED) throw PaymentRefundNotAllowedException() // 동시에 결정됐다
            val refunds = tx.listRefunds(order.id)
            requireNoneLanded(gateways, refunds, retriedByJob = false)
            if (!(order.status == PaymentOrderStatus.PAID || order.status == PaymentOrderStatus.PARTIALLY_REFUNDED)) throw PaymentRefundNotAllowedException()
            requireNoRefundMismatch(order, retriedByJob = false)
            requireMode(gateways, order)
            val asked = refund.amount.amount
            val value = amountFor(order, refunds, amount ?: asked, excluding = refund.id)
            if (value > asked) throw PaymentRefundAmountExceededException() // 요청한 것보다 많이는 돌려주지 않는다
            val now = writer.now()
            val sent = writer.transitionRefund(tx, refund, PaymentRefundStatus.PENDING, PaymentEventType.REFUND_SENT, PaymentActor.OPERATOR, operatorId) {
                it.copy(
                    amount = PaymentAmount(value, it.amount.currency), requestedAmount = asked.takeIf { _ -> value != asked }, decidedBy = operatorId,
                    expectedRemaining = RefundLines.baseOf(order) - order.refundedAmount - value, sentAt = now, keepSubscription = !endSubscription,
                )
            }
            enqueueSettle(sent)
            Claimed(order, sent, false)
        }
        return execute(claimed.order, claimed.refund, gateways, operatorId)
    }

    /**
     * 운영자가 **막힌 구독 결제 주문**(결제사가 끝내 답하지 않아 `CONFIRMING` 으로 남은 것)을 「결제 안 됨」(`FAILED`)으로 닫는다 — 구독이 그 주문 때문에 쥔 자리가 풀린다.
     * **막 나간 승인은 닫지 않는다** - `CONFIRM_UNRESOLVED` 표시가 있거나 `admin.stale-after` 보다 오래 확인 중일 때만. 닫기 전에 결제사에 **한 번 더 묻는다**: 돈이 들어간 것으로 나오면 닫지 않고 정상 `PAID` 처리로 맞추고, 아직 처리 중이거나 주문이 어긋나 있으면 [PaymentOrderNotClosableException].
     * 주문 번호로 물을 수 없는 결제사(카카오페이)의 결제 키 없는 주문은 「없다」는 대답을 믿지 않는다 - [confirmedAtProvider](운영자가 결제사 화면에서 확인했다)일 때만 닫고 아니면 [PaymentOrderCloseNeedsConfirmationException].
     * 물을 수 없으면(결제사 오류 · 대답 없음) 닫지 않는다 — [sync] 와 같은 예외. 이력에 운영자와 `OPERATOR_CLOSED` 가 남는다.
     */
    fun closeStuckSubscriptionCharge(operatorId: String, orderId: String, confirmedAtProvider: Boolean = false): PaymentOrder {
        store.requireNoOpenTransaction("PaymentRefunds.closeStuckSubscriptionCharge")
        val order0 = store.findOrder(orderId) ?: throw PaymentOrderNotFoundException()
        if (order0.originType != PaymentOriginType.SUBSCRIPTION || order0.status != PaymentOrderStatus.CONFIRMING) throw PaymentOrderNotClosableException()
        // 막 나간 승인은 결제사가 아직 모를 뿐이다 - 「확인 필요」(끝내 못 물음)이거나 운영자 목록의 오래된 확인 중([PaymentProperties.Admin.staleAfter])일 때만 닫는다
        val stale = order0.confirmStartedAt?.let { !it.isAfter(writer.now().minus(properties.admin.staleAfter)) } ?: true
        if (order0.reviewReason != PaymentReviewReason.CONFIRM_UNRESOLVED && !stale) throw PaymentOrderNotClosableException()
        val gateway = try {
            router.gateway(order0.provider, PaymentLookupGateway::class)
        } catch (e: PaymentProviderNotFoundException) {
            log.warn("closing a subscription charge: the provider is not available order={} provider={}", orderId, e.providerId)
            throw PaymentUnavailableException()
        }
        if (gateway.mode != order0.providerMode) throw PaymentModeMismatchException()
        val at = writer.now()
        val snapshot = try {
            gateway.lookup(order0.lookupQuery())
        } catch (e: PaymentProviderException) {
            throw e
        } catch (e: Exception) {
            log.warn("closing a subscription charge: the lookup failed order={} exception={}", orderId, e.javaClass.simpleName)
            throw PaymentUnavailableException()
        }
        return store.inTransaction { tx ->
            val ctx = ConvergeContext(gateway.mode, ConvergeSource.SYNC, PaymentActor.OPERATOR, operatorId, at)
            val locked = tx.lockOrder(orderId) ?: throw PaymentOrderNotFoundException()
            if (locked.status != PaymentOrderStatus.CONFIRMING) return@inTransaction locked // 그 사이 다른 길이 끝냈다 — 닫을 것이 없다
            if (snapshot == null) {
                // 주문 번호로 물을 수 없는 결제사의 키 없는 주문은 「없다」가 답이 아니다 - 운영자가 결제사 화면에서 확인했다고 밝힐 때만 닫는다
                if (!gateway.nullMeansNoPayment(locked) && !confirmedAtProvider) throw PaymentOrderCloseNeedsConfirmationException()
                return@inTransaction convergence.declined(tx, locked, OPERATOR_CLOSED, ctx).order
            }
            // 결제사가 아는 결제다 — 받았다면 정상 PAID, 실패 · 만료면 정상으로 닫힌다. 그 어느 쪽도 아니면(처리 중 · 어긋남) 닫지 않는다
            val converged = convergence.converge(tx, locked, snapshot, ctx).order
            if (converged.status == PaymentOrderStatus.CONFIRMING) throw PaymentOrderNotClosableException()
            converged
        }
    }

    /**
     * 「결제사와 맞추기」 — 결제사에 묻고 장부를 맞춘다(결제사 관리 화면의 취소 포함). 모름으로 남은 환불이 있으면 정산한다. 돌려주는 것은 맞춘 뒤의 주문.
     * 물을 수 없으면 [PaymentProviderException](결제사가 오류로 답함) 또는 [PaymentUnavailableException](대답이 없음).
     * 모드가 다르면 409([PaymentModeMismatchException]) — 돈이 움직였을 수 있는 `CONFIRMING` · 결제된 주문에는 `MODE_MISMATCH` 를 표시하고, `PENDING`(승인을 선점한 적 없다 — 만료 작업이 닫는다)과 끝난 주문([isFinished])에는 표시하지 않는다.
     */
    fun sync(operatorId: String, orderId: String): PaymentOrder {
        store.requireNoOpenTransaction("PaymentRefunds.sync")
        val order0 = store.findOrder(orderId) ?: throw PaymentOrderNotFoundException()
        if (order0.settlement.isOffProvider) return order0   // 결제사가 모르는 주문 - 맞출 것이 없다
        val gateway = try {
            router.gateway(order0.provider, PaymentLookupGateway::class)
        } catch (e: PaymentProviderNotFoundException) {
            log.warn("payment sync: the provider is not available order={} provider={}", orderId, e.providerId)
            throw PaymentUnavailableException()
        }
        val context = { at: java.time.Instant? -> ConvergeContext(gateway.mode, ConvergeSource.SYNC, PaymentActor.OPERATOR, operatorId, at) }
        if (gateway.mode != order0.providerMode) {
            // 끝난 주문(닫힌 상태 · 열린 환불 없는 전액 환불)과 `PENDING` 은 돈이 걸려 있지 않아 표시하지 않고 409 만 낸다(웹훅 처리기가 `CONFIRMING` 에만 표시하는 것과 같은 결)
            store.inTransaction { tx ->
                val locked = tx.lockOrder(orderId) ?: return@inTransaction
                if (locked.status != PaymentOrderStatus.PENDING && !isFinished(locked, tx.listRefunds(orderId))) convergence.flagReview(tx, locked, PaymentReviewReason.MODE_MISMATCH, context(null))
            }
            throw PaymentModeMismatchException()
        }
        val at = writer.now()
        val snapshot = try {
            gateway.lookup(order0.lookupQuery())
        } catch (e: PaymentProviderException) {
            throw e
        } catch (e: Exception) {
            log.warn("payment sync lookup failed order={} exception={}", orderId, e.javaClass.simpleName)
            throw PaymentUnavailableException()
        }
        return store.inTransaction { tx ->
            val ctx = context(at)
            val found = tx.lockOrder(orderId) ?: throw PaymentOrderNotFoundException()
            // 창 마감 결제사의 `CONFIRM_UNRESOLVED`(묻지 못해 단 표시) - 유예 뒤 결제사가 돈을 잡지 않았다고 답하면(없음 · 진행 중 · 실패 · 만료, 만료 작업과 같은 판정) 푼다.
            // 표시된 `PENDING` 은 만료처럼 닫는다(안 닫으면 그 품목을 다시 살 수 없다), 닫힌 줄은 표시만 푼다. 그 뒤 창이 끝나 돈이 잡히면 늦은 승인 · 웹훅이 다시 연다
            // 주문 번호로 물을 수 없는 결제사의 키 없는 줄은 빈 답이 「결제 없음」이 아니다 - 아래 404 로 가서 손 마감을 기다린다
            val notTaken = if (snapshot == null) gateway.nullMeansNoPayment(found) else snapshot.status in CAPTURE_NOT_TAKEN
            if (notTaken && properties.stuckCapture(found) && !convergence.before(properties.closableAt(found))) {
                return@inTransaction convergence.expireUnpaid(tx, found, ctx.copy(source = ConvergeSource.EXPIRE)).order
            }
            if (notTaken && found.status.isClosed && found.reviewReason == PaymentReviewReason.CONFIRM_UNRESOLVED && properties.capturesAtWindow(found.provider)) {
                return@inTransaction writer.touch(tx, found, PaymentEventType.CONVERGED, ctx.actor, ctx.actorId, "CONFIRM_UNRESOLVED_CLEARED") { it.copy(reviewReason = null) }
            }
            // 창 마감 결제사의 결제창을 그만둔 `CONFIRMING`(표시된 줄 포함) - 조회 작업과 같은 판정으로 닫는다(안 닫으면 품목 자리를 영원히 쥔다)
            if (snapshot != null && convergence.windowAbandoned(found, snapshot, properties)) {
                return@inTransaction convergence.expireAbandonedWindow(tx, found, ctx).order
            }
            // 결제사가 그 결제를 모르거나 아직 끝 상태를 말하지 못하면 모드 표시를 풀지 않는다 — 풀면 확정 중 · 결제 전 주문의 죽은 조회 · 만료 작업이 돌아오지 않은 채 목록에서 사라진다
            if (snapshot == null) throw PaymentProviderPaymentNotFoundException() // 결제사에 그 결제가 없다 — 맞출 것이 없고 장부는 그대로다(모드가 달랐다면 위에서 표시를 찍고 409 로 이미 끝났다 — 이 줄에 닿은 호출은 표시를 찍지 않았다)
            val locked = if (snapshot.status == ProviderPaymentStatus.IN_PROGRESS) found else releaseModeMismatch(tx, found, ctx)
            // 맞추기 전에 이미 있던 일감만 다시 넣는다 — 이 맞추기가 새로 만든 것은 그 자리에서 작업이 들어갔다
            val wasPaid = locked.status.isPaidFamily
            val unapplied = SupplyWork.unapplied(tx.listRefunds(orderId))
            val converged = convergence.converge(tx, locked, snapshot, ctx).order
            val pending = tx.listRefunds(orderId).filter { it.status == PaymentRefundStatus.PENDING }
            pending.forEach { settlement.settle(tx, tx.lockOrder(orderId)!!, it.id, snapshot, at, ctx, properties.refund) }
            // 정산이 줄을 닫았으면 그 줄이 쥐고 있던 표시를 풀 수 있는지 한 번 더 본다(같은 스냅샷 — 몇 번 불려도 결과가 같다)
            if (pending.isNotEmpty()) convergence.converge(tx, tx.lockOrder(orderId)!!, snapshot, ctx)
            requeueSupplyWork(tx, orderId, wasPaid, unapplied, ctx)
            tx.lockOrder(orderId) ?: converged
        }
    }

    /** 끝난 주문 — 닫힌 상태(`FAILED` · `EXPIRED` · `CANCELED`)이거나 전액 환불(`REFUNDED`)이고 열린 환불 줄이 없다. 열린 환불 줄이 있으면 돈이 걸려 있어 끝난 주문이 아니다. */
    private fun isFinished(order: PaymentOrder, refunds: List<PaymentRefund>): Boolean =
        (order.status.isClosed || order.status == PaymentOrderStatus.REFUNDED) && refunds.none { PaymentRefundTransitions.isOpen(it.status) }

    /**
     * `MODE_MISMATCH` 는 지금 끼워진 결제사의 모드가 주문의 모드와 같으면 풀린다(이 맞추기에 들어왔다는 것이 곧 같다는 뜻이다). 다른 이유는 건드리지 않는다.
     * 결제사가 그 결제를 모르거나 끝 상태를 말하지 못하면(조회가 null · `IN_PROGRESS`) 부르지 않는다. 풀린 뒤의 미지급 · 미회수는 [sync] 끝의 [requeueSupplyWork] 가 다시 넣는다.
     */
    private fun releaseModeMismatch(tx: PaymentLedgerTx, order: PaymentOrder, ctx: ConvergeContext): PaymentOrder {
        if (order.reviewReason != PaymentReviewReason.MODE_MISMATCH || order.providerMode != ctx.currentMode) return order
        return writer.touch(tx, order, PaymentEventType.CONVERGED, ctx.actor, ctx.actorId, "MODE_MISMATCH_CLEARED") { it.copy(reviewReason = null) }
    }

    /**
     * 사람이 누른 맞추기가 **끝나지 않은 지급 · 회수**를 다시 돌린다: 맞추기 전부터 미지급이던 `PAID` 계열 주문(지급 전에 전액 환불된 주문은 지급을 건너뛰므로 제외)에 지급 작업을,
     * 맞추기 전부터 미회수이던 `SUCCEEDED` 환불에 회수 작업을 **한 번씩** 넣는다(작업은 멱등이지만 한 번의 맞추기에 한 번만). 그 뒤 두 지급 쪽 이유(`FULFILMENT_UNRESOLVED` ·
     * `REFUND_APPLY_UNRESOLVED`)는 푼다 — 다시 죽으면 죽은 작업의 고리가 다시 찍는다. 돈 쪽 이유는 건드리지 않는다.
     */
    private fun requeueSupplyWork(tx: PaymentLedgerTx, orderId: String, wasPaid: Boolean, unapplied: List<String>, ctx: ConvergeContext) {
        val current = tx.lockOrder(orderId) ?: return
        if (wasPaid) supply.requeueFulfil(current)
        supply.requeueApply(tx, unapplied)
        val reason = current.reviewReason ?: return
        if (!reason.isMoney) {
            writer.touch(tx, current, PaymentEventType.CONVERGED, ctx.actor, ctx.actorId, reason.name + "_CLEARED") { it.copy(reviewReason = null) }
        }
    }

    // --- 안쪽 ---

    /** [unsettled] 는 환불 전 확인이 결제사에 묻기 **전에** 결과를 모르던(`PENDING`) · 닫혀 있던(`FAILED`) 환불 줄 id — [precheck] 의 표시와 [requireNoneLanded] 가 본다. */
    private class Gateways(val refund: PaymentRefundGateway, val lookup: PaymentLookupGateway?, val unsettled: Set<String>)

    private class Claimed(val order: PaymentOrder, val refund: PaymentRefund, val replayed: Boolean)

    /**
     * ⓪ 환불 전 확인: 결제사에 묻고 [PaymentConvergence.converge] 로 장부를 먼저 맞춘다(장부가 모르는 취소 · 늦게 도착한 앞선 환불). **물을 수 없으면 환불을 보내지 않는다**
     * ([PaymentRefundNotSentException]) — 오류 뒤 멱등 키를 바꿔 같은 요청을 다시 보내는 것은 위험하다.
     * **`REFUND_MISMATCH` 표시가 이미 있거나, 결제사에 그 결제가 없거나 「받지 않았다」(진행 중 · 실패 · 만료)고 하거나, 맞춘 뒤에도 결제사의 남은 금액이 장부와 다르면 보내지 않는다**([PaymentRefundNotAllowedException]) — 숫자가 어긋난 채 돈을 더 보내지 않는다. 먼저 「결제사와 맞추기」.
     * 판정은 검토 이유 칸에 기대지 않고 **맞춘 뒤의 숫자**로 한다(다른 이유가 칸을 차지한 주문에서도 같다). 이미 있는 표시는 묻기 전에 막고(이 확인의 맞추기가 표시를 풀고 곧바로 보내는 길이 되지 않게),
     * 선점 락 안에서 한 번 더 본다([requireNoRefundMismatch]).
     * **운영자가 못 본 환불 성공**([RefundSettlement.UNREVIEWED_LANDINGS] 표시 줄)이 있으면 칸과 상관없이 보내지 않는다 — 이 확인이 결과를 모르던 줄을 성공으로 맞추면 그 줄에도 표시를 남긴다(되살린 줄은 [RefundLines.revive] 가 남긴다).
     * 표시는 표시된 뒤에 사람이 누른 맞추기만 지우므로 옛 화면의 두 번째 클릭 · 같은 키 다시 보내기 · 승인도 막힌다.
     * 구독 중도 해지의 환불([retriedByJob])은 이렇게 막히면 [PaymentRefundNotSentException] 이다 — 해지 작업이 기다렸다가, 운영자가 맞춘 뒤 맞춘 장부로 금액을 다시 셈해 보낸다.
     */
    private fun precheck(order: PaymentOrder, actorId: String, retriedByJob: Boolean): Gateways {
        if (!(order.status == PaymentOrderStatus.PAID || order.status == PaymentOrderStatus.PARTIALLY_REFUNDED) || order.providerPaymentId == null) throw PaymentRefundNotAllowedException()
        val listed = store.listRefunds(order.id)
        if (listed.any { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS }) refuseHeld(order.id, landed = true, retriedByJob)
        if (order.reviewReason == PaymentReviewReason.REFUND_MISMATCH) refuseHeld(order.id, landed = false, retriedByJob)
        // 묻기 전에 모아 둔다 — 이 확인(또는 그 사이 다른 길)의 맞추기가 이 줄들을 성공으로 되살리면 운영자가 본 장부에는 없던 돈이 이미 나간 것이다
        val unsettled = listed.filter { it.status == PaymentRefundStatus.PENDING || it.status == PaymentRefundStatus.FAILED }.mapTo(HashSet()) { it.id }
        val gateways = notSent {
            val refund = router.gateway(order.provider, PaymentRefundGateway::class)
            Gateways(refund, if (refund.refundsWithoutLookup) lookupIfAny(order.provider) else router.gateway(order.provider, PaymentLookupGateway::class), unsettled)
        }
        requireMode(gateways, order)
        // 조회가 없고 환불만 밝힌 결제사 - 물을 수 없다. 장부(위의 상태 · 표시, 선점 락 안의 모드 · 운영자가 본 남은 금액)만 보고 보낸다
        val lookup = gateways.lookup ?: return gateways
        val at = writer.now()
        val snapshot = try {
            lookup.lookup(PaymentLookupQuery(order.providerPaymentId, null, recurring = order.originType == PaymentOriginType.SUBSCRIPTION))
        } catch (e: Exception) {
            log.warn("refund pre-check lookup failed order={} exception={}; no refund was sent", order.id, e.javaClass.simpleName)
            throw PaymentRefundNotSentException()
        }
        val context = ConvergeContext(lookup.mode, ConvergeSource.REFUND, PaymentActor.OPERATOR, actorId, at)
        val blocked = store.inTransaction { tx ->
            val locked = tx.lockOrder(order.id) ?: throw PaymentOrderNotFoundException()
            if (snapshot == null || !RefundLines.received(snapshot)) {
                // 장부는 결제됐다는데 결제사에 그 결제가 없거나 「받지 않았다」(진행 중 · 실패 · 만료)고 한다 — 환불을 보내지 않는다
                convergence.flagReview(tx, locked, PaymentReviewReason.REFUND_MISMATCH, context)
                return@inTransaction true
            }
            val converged = markLanded(tx, convergence.converge(tx, locked, snapshot, context).order, unsettled, context)
            if (tx.listRefunds(order.id).any { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS }) return@inTransaction null // 표시는 남기고(커밋) 밖에서 막는다
            // 판정은 검토 이유 칸이 아니라 맞춘 뒤의 숫자로 한다 — 칸을 다른 이유가 차지하고 있으면 표시가 찍히지 않는다
            converged.reviewReason == PaymentReviewReason.REFUND_MISMATCH || !RefundLines.remainingAgrees(converged, snapshot)
        }
        if (blocked == null) refuseHeld(order.id, landed = true, retriedByJob)
        if (blocked == true) refuseHeld(order.id, landed = false, retriedByJob)
        // 결제사가 검토 중으로 쥔 환불이 있는 거래에는 새 환불을 만들 수 없다(Paddle) - 보내지 않는다
        if (snapshot?.pendingRefunds?.isNotEmpty() == true) throw PaymentRefundInProgressException()
        return gateways
    }

    /**
     * 환불 전 확인 구간 **안에서만** 결제사를 고르지 못한 실패(없음 · 길 못 찾음)를 `503 UNAVAILABLE`("아무것도 보내지 않았다")로, 능력이 없는 결제사는 `409 REFUND_UNSUPPORTED` 로 옮긴다 — 장부 코드(`PROVIDER_NOT_FOUND` 등)가
     * 프론트에서 "모름"으로 읽히는 일이 없게. 이 함수는 [precheck] 에서만 불리므로 **환불 줄을 선점한 뒤에는 이 번역이 걸릴 수 없다**(위치가 보증한다).
     */
    private inline fun <T> notSent(call: () -> T): T =
        try {
            call()
        } catch (e: PaymentProviderNotFoundException) {
            log.warn("refund not sent: the payment provider is not available provider={}", e.providerId)
            throw PaymentUnavailableException()
        } catch (e: PaymentRoutingException) {
            log.warn("refund not sent: no payment provider route")
            throw PaymentUnavailableException()
        } catch (e: PaymentCapabilityUnsupportedException) {
            log.warn("refund not sent: {}", e.message)
            throw PaymentRefundUnsupportedException()
        }

    /**
     * 환불 전 확인의 맞추기가 결과를 모르던(`PENDING`) 줄을 성공으로 맞췄으면 그 줄에 [RefundSettlement.LANDED_UNSEEN] 을 달고 주문에 `REFUND_MISMATCH` 를 찍는다(칸을 다른 이유가 쥐고 있어도 경보).
     * 운영자가 본 장부에는 그 돈이 없었다 — 그 장부를 보고 내린 결정이 같은 돈을 또 보내지 않게 한다. 되살린 줄(`FAILED` 였던)은 이미 표시가 있다.
     */
    private fun markLanded(tx: PaymentLedgerTx, order: PaymentOrder, unsettled: Set<String>, context: ConvergeContext): PaymentOrder {
        val landed = tx.listRefunds(order.id).filter { it.id in unsettled && it.status == PaymentRefundStatus.SUCCEEDED && it.failureCode == null }
        if (landed.isEmpty()) return order
        landed.forEach { tx.updateRefund(it.copy(failureCode = RefundSettlement.LANDED_UNSEEN, updatedAt = writer.now())) }
        return convergence.flagReview(tx, order, PaymentReviewReason.REFUND_MISMATCH, context, alertWhenHeld = true).order
    }

    /**
     * 선점 락 안: 운영자가 못 본 환불 성공 표시가 있거나, 환불 전 확인을 시작할 때 결과를 모르던 · 닫혀 있던 줄이 그 뒤(확인과 선점 사이) `SUCCEEDED` 가 됐으면 **보내지 않는다** —
     * 그 환불은 이미 나갔고, 이번 결정은 그것을 모르는 장부를 보고 내린 것이다(같은 돈이 두 번 나간다). 다른 운영자의 환불이 그 사이 정상으로 이뤄진 경우도 같다 — 맞춘 장부를 보고 다시 결정한다.
     * 구독 중도 해지의 환불([retriedByJob])은 [PaymentRefundNotSentException] 이다 — 해지 작업이 기다렸다가 맞춘 장부로 금액을 다시 셈해 보낸다.
     * 주문이 이미 전액 환불이면 [openable] 이 먼저 막으므로 그보다 앞에서 부른다(같은 이유로 같은 예외를 받게).
     */
    private fun requireNoneLanded(gateways: Gateways, refunds: List<PaymentRefund>, retriedByJob: Boolean) {
        if (refunds.any { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS }) refuseHeld(refunds.first().orderId, landed = true, retriedByJob)
        if (refunds.none { it.id in gateways.unsettled && it.status == PaymentRefundStatus.SUCCEEDED }) return
        refuseHeld(refunds.first().orderId, landed = true, retriedByJob)
    }

    /**
     * 사람이 장부를 맞춰야 해서 보내지 않는다([landed] 면 운영자가 못 본 환불 성공, 아니면 `REFUND_MISMATCH`). 운영자의 결정은 [PaymentRefundNotAllowedException] — 맞춘 장부를 보고 다시 결정한다.
     * 구독 중도 해지의 환불([retriedByJob])은 [PaymentRefundNotSentException] — 해지 작업이 다시 오고, 맞춘 뒤에는 맞춘 장부로 금액을 다시 셈해 보낸다(손님 몫이 사라지지 않게).
     */
    private fun refuseHeld(orderId: String, landed: Boolean, retriedByJob: Boolean): Nothing {
        if (retriedByJob) {
            log.warn("refund not sent: the order waits for a person to sync it with the provider; the cancel task works the amount out again order={}", orderId)
            throw PaymentRefundNotSentException()
        }
        if (!landed) throw PaymentRefundNotAllowedException()
        log.warn("refund not sent: an earlier refund of the order settled that the deciding ledger did not show; sync with the provider and decide again order={}", orderId)
        throw PaymentRefundNotAllowedException(LANDED_MESSAGE)
    }

    /** 선점 락 안: 확인과 선점 사이에 `REFUND_MISMATCH` 가 찍혔으면 보내지 않는다. */
    private fun requireNoRefundMismatch(order: PaymentOrder, retriedByJob: Boolean) {
        if (order.reviewReason == PaymentReviewReason.REFUND_MISMATCH) refuseHeld(order.id, landed = false, retriedByJob)
    }

    private fun requireMode(gateways: Gateways, order: PaymentOrder) {
        if (gateways.refund.mode != order.providerMode || (gateways.lookup != null && gateways.lookup.mode != order.providerMode)) throw PaymentModeMismatchException()
    }

    /** 환불만 밝힌 결제사([PaymentRefundGateway.refundsWithoutLookup])의 조회 - 능력이 없으면 null(그래도 환불은 연다). */
    private fun lookupIfAny(provider: String): PaymentLookupGateway? =
        try {
            router.gateway(provider, PaymentLookupGateway::class)
        } catch (_: PaymentCapabilityUnsupportedException) {
            null
        }

    /** 결제사 없이 끝난 주문(쿠폰 0원 · 결제 면제)은 돌려줄 돈이 없다 - 다른 어떤 검사보다 먼저 이 이유로 거절한다. */
    private fun requireMoneyPaid(order: PaymentOrder) {
        if (order.settlement.isOffProvider) throw PaymentNothingToRefundException()
    }

    /** 락 안: 환불할 수 있는 상태이고 열린 환불이 없어야 한다. 돌려주는 것은 이 주문의 환불 줄. */
    private fun openable(order: PaymentOrder, refunds: List<PaymentRefund>): List<PaymentRefund> {
        if (!(order.status == PaymentOrderStatus.PAID || order.status == PaymentOrderStatus.PARTIALLY_REFUNDED)) throw PaymentRefundNotAllowedException()
        if (refunds.any { PaymentRefundTransitions.isOpen(it.status) }) throw PaymentRefundInProgressException()
        return refunds
    }

    /** 락 안: `결제액 - 환불된 금액 - 열린 환불`([excluding] 줄은 뺀다) 과 견준다. 생략하면 남은 전액. */
    private fun amountFor(order: PaymentOrder, refunds: List<PaymentRefund>, requested: Long?, excluding: String?): Long {
        val open = refunds.filter { PaymentRefundTransitions.isOpen(it.status) && it.id != excluding }.sumOf { it.amount.amount }
        val refundable = RefundLines.baseOf(order) - order.refundedAmount - open
        val value = requested ?: refundable
        if (value <= 0 || value > refundable) throw PaymentRefundAmountExceededException()
        return value
    }

    private fun newLine(order: PaymentOrder, status: PaymentRefundStatus, origin: PaymentRefundOrigin, amount: Long, reason: PaymentRefundReason, dedupe: String, by: String, now: java.time.Instant) =
        PaymentRefund(
            id = lines.newRefundId(), orderId = order.id, status = status, origin = origin, amount = PaymentAmount(amount, order.amount.currency), reasonCode = reason.name,
            openKey = null, dedupeKey = dedupe, providerRefundId = null, expectedRemaining = null, requestedBy = by, decidedBy = null, failureCode = null,
            requestedAt = now, sentAt = null, completedAt = null, appliedAt = null, createdAt = now, updatedAt = now,
        )

    private fun enqueueSettle(refund: PaymentRefund) {
        enqueue.enqueue(PaymentTask(PaymentTaskTypes.REFUND_RECONCILE, refund.id, runAt = writer.now().plus(properties.refund.settleDelay), maxAttempts = properties.reconcile.maxAttempts))
    }

    /** ② 호출(락 밖)과 ③ 확정. */
    private fun execute(order: PaymentOrder, refund: PaymentRefund, gateways: Gateways, operatorId: String): RefundOutcome {
        val request = PaymentRefundRequest(
            providerPaymentId = checkNotNull(order.providerPaymentId), amount = refund.amount, reason = PaymentRefundReason.parse(refund.reasonCode)?.providerText,
            provider = order.provider, idempotencyKey = IdempotencyKey(refund.id), recurring = order.originType == PaymentOriginType.SUBSCRIPTION,
            expectedRemaining = refund.expectedRemaining,
        )
        val result = try {
            gateways.refund.refund(request)
        } catch (e: Exception) {
            return when (PaymentFailures.outcomeOf(e)) {
                PaymentFailureOutcome.DEFINITIVE -> decline(order, refund, gateways, PaymentFailures.providerCodeOf(e), operatorId)
                PaymentFailureOutcome.UNKNOWN -> unknown(order, refund, operatorId, e.javaClass.simpleName)
            }
        }
        return settle(order, refund, gateways, result, operatorId)
    }

    private fun decline(order: PaymentOrder, refund: PaymentRefund, gateways: Gateways, providerCode: String?, operatorId: String): RefundOutcome {
        val code = LedgerValues.code(providerCode) ?: "REFUND_DECLINED"
        val closed = store.inTransaction { tx ->
            tx.lockOrder(order.id) ?: return@inTransaction null
            val current = tx.lockRefund(refund.id) ?: return@inTransaction null
            if (current.status != PaymentRefundStatus.PENDING) return@inTransaction current // 그 사이 다른 길이 먼저 끝냈다
            writer.transitionRefund(tx, current, PaymentRefundStatus.FAILED, PaymentEventType.REFUND_FAILED, PaymentActor.OPERATOR, operatorId, code) {
                it.copy(failureCode = code, completedAt = writer.now())
            }
        }
        if (closed?.status == PaymentRefundStatus.FAILED) throw PaymentRefundDeclinedException(gateways.refund.refundDeclineCategory(code), code)
        return outcomeOf(closed ?: refund)
    }

    private fun unknown(order: PaymentOrder, refund: PaymentRefund, operatorId: String, cause: String): RefundOutcome {
        log.warn("payment refund outcome unknown refund={} order={} exception={}", refund.id, order.id, cause)
        store.inTransaction { tx ->
            tx.lockOrder(order.id) ?: return@inTransaction
            val current = tx.lockRefund(refund.id) ?: return@inTransaction
            if (current.status == PaymentRefundStatus.PENDING) {
                tx.appendEvent(writer.refundEvent(order.id, refund.id, PaymentEventType.REFUND_UNKNOWN, PaymentActor.OPERATOR, operatorId, from = current.status, to = current.status))
            }
        }
        return outcomeOf(refund)
    }

    /**
     * 응답이 있을 때: 환불됨이고 금액 · 남은 금액 · 거래 키가 줄과 맞고 장부가 받을 수 있는 금액일 때만 `SUCCEEDED`. 맞지 않으면 줄을 `PENDING` 으로 두고 조회 정산에 맡긴다
     * (어긋남이면 `REFUND_MISMATCH` 와 줄의 `failure_code=RESULT_MISMATCH` — 사람이 맞추기로 풀 때까지 자동으로 닫지 않는다).
     * 응답이 "처리 중"이면 줄에 접수 표시(`PROVIDER_PENDING`)를 남긴다 — 타임아웃(아무 답이 없었다)과 달리 정산이 `NOT_APPLIED` 로 닫지 않는다.
     * **줄이 이미 `PENDING` 이 아닌데** 응답이 장부가 모르는 취소를 말하면 그 증거를 버리지 않는다([lateResult]).
     */
    private fun settle(order: PaymentOrder, refund: PaymentRefund, gateways: Gateways, result: PaymentOperationResult, operatorId: String): RefundOutcome {
        val amountOk = result.amount?.sameAs(refund.amount) == true
        val remainingOk = result.remaining == null || (result.remaining.amount == refund.expectedRemaining && result.remaining.normalizedCurrency == refund.amount.normalizedCurrency)
        val transaction = LedgerValues.code(result.providerOperationId)
        val refunded = result.status == PaymentOperationStatus.REFUNDED
        val samePayment = result.providerPaymentId == order.providerPaymentId
        val clean = refunded && amountOk && remainingOk && transaction != null && samePayment
        val context = ConvergeContext(gateways.refund.mode, ConvergeSource.REFUND, PaymentActor.OPERATOR, operatorId)
        // 줄이 이미 닫혔을 것 같으면 락 밖에서 먼저 결제사의 취소 목록을 받아 둔다(락 안에서는 결제사를 부르지 않는다). 락 안에서 다시 확인한다.
        val lateHint = refunded && samePayment && store.findRefund(refund.id)?.let { isLate(it, transaction) } == true
        val at = writer.now()
        val lateSnapshot = if (lateHint) lookupQuietly(order, gateways) else null
        store.inTransaction { tx ->
            val locked = tx.lockOrder(order.id) ?: return@inTransaction
            val current = tx.lockRefund(refund.id) ?: return@inTransaction
            if (current.status != PaymentRefundStatus.PENDING) {
                if (refunded && samePayment) lateResult(tx, locked, current, transaction, lateSnapshot, context.copy(snapshotAt = at, answeringRefundId = current.id), operatorId)
                return@inTransaction
            }
            val fits = lines.fits(locked, current.amount)
            when {
                clean && fits -> lines.succeed(tx, locked, current, transaction, writer.now(), PaymentActor.OPERATOR, operatorId)
                refunded && result.amount != null && (!(amountOk && remainingOk) || (clean && !fits)) -> {
                    convergence.flagReview(tx, locked, PaymentReviewReason.REFUND_MISMATCH, context)
                    writer.transitionRefund(tx, current, PaymentRefundStatus.PENDING, PaymentEventType.REFUND_UNKNOWN, PaymentActor.OPERATOR, operatorId, RefundSettlement.RESULT_MISMATCH) {
                        it.copy(failureCode = RefundSettlement.RESULT_MISMATCH)
                    }
                }
                result.status == PaymentOperationStatus.PENDING && samePayment && current.failureCode == null ->
                    // 접수 번호를 준 결제사(Paddle)면 줄에 박는다 - 웹훅이 그 번호로 이 줄을 끝낸다
                    writer.transitionRefund(tx, current, PaymentRefundStatus.PENDING, PaymentEventType.REFUND_UNKNOWN, PaymentActor.OPERATOR, operatorId, RefundSettlement.PROVIDER_PENDING) {
                        it.copy(failureCode = RefundSettlement.PROVIDER_PENDING, providerRefundId = it.providerRefundId ?: transaction)
                    }
                else -> tx.appendEvent(writer.refundEvent(order.id, refund.id, PaymentEventType.REFUND_UNKNOWN, PaymentActor.OPERATOR, operatorId, null, current.status, current.status))
            }
        }
        val after = outcomeOf(refund)
        if (after.refund.status == PaymentRefundStatus.SUCCEEDED) applier.tryApply(refund.id)
        return after
    }

    /** 환불됨 응답이 닫힌 줄에 도착했고 그 응답이 말하는 취소를 장부가 모를 수 있는가(락 밖의 추측 — 락 안에서 다시 확인한다). 거래 키가 없는 응답은 `FAILED` 줄에서만 의미가 있다. */
    private fun isLate(line: PaymentRefund, transaction: String?): Boolean =
        line.status != PaymentRefundStatus.PENDING && if (transaction != null) line.providerRefundId != transaction else line.status == PaymentRefundStatus.FAILED

    /**
     * 환불됨 응답이 도착했는데 줄은 이미 `PENDING` 이 아니다(다른 길이 먼저 `NOT_APPLIED` 로 닫았다 · 같은 금액의 콘솔 취소가 이 줄에 짝지어졌다).
     * 응답의 거래 키를 장부의 어느 줄도 모르면 **나간 돈이 장부에 없다** — 이력(`LATE_RESULT`)과 로그를 남기고, 받아 둔 결제사의 취소 목록으로 [PaymentConvergence.converge] 를 돌려 장부에 넣은 뒤
     * 줄에 [RefundSettlement.LATE_RESULT] 를 달고 마지막에 `REFUND_MISMATCH` 를 찍는다(다시 눌러 이중 환불이 되지 않게 — 표시가 있는 주문에는 환불을 보내지 않는다. 줄의 표시는 이 표시가
     * 자동 맞추기로 몇 초 만에 풀리지 않게 한다 — 사람이 누른 맞추기만 푼다). 목록을 못 받았으면 표시만 한다.
     * **거래 키가 없는 응답**이 `FAILED` 줄에 도착해도 같다 — 어느 취소인지 알 수 없으니 조용히 버리지 않고 표시한다(`SUCCEEDED` 줄은 이미 그 취소를 안다).
     */
    private fun lateResult(tx: PaymentLedgerTx, order: PaymentOrder, current: PaymentRefund, transaction: String?, snapshot: PaymentSnapshot?, context: ConvergeContext, operatorId: String) {
        if (transaction == null) {
            if (current.status != PaymentRefundStatus.FAILED) return
        } else if (tx.listRefunds(order.id).any { it.providerRefundId == transaction }) {
            return
        }
        log.warn("payment refund result arrived after the line was closed refund={} order={} status={} withTransactionKey={}", current.id, order.id, current.status, transaction != null)
        // 번호 없이 닫힌 줄에 같은 금액의 취소가 결제사 목록에 있다 - 그 취소의 번호를 줄에 붙이면 맞추기가 결제사 말대로 줄을 되살린다(새 줄을 따로 넣어 두 번 세지 않는다)
        if (transaction != null && current.status == PaymentRefundStatus.FAILED && current.providerRefundId == null &&
            snapshot?.refunds?.any { LedgerValues.code(it.providerRefundId) == transaction && it.amount.sameAs(current.amount) } == true
        ) {
            tx.updateRefund(current.copy(providerRefundId = transaction, updatedAt = writer.now()))
        }
        val converged = if (snapshot != null) convergence.converge(tx, order, snapshot, context).order else order
        if (tx.lockRefund(current.id)?.status == PaymentRefundStatus.SUCCEEDED) return // 결제사 말대로 되살렸다 - 표시할 것이 없다
        tx.appendEvent(writer.refundEvent(order.id, current.id, PaymentEventType.REFUND_UNKNOWN, PaymentActor.OPERATOR, operatorId, RefundSettlement.LATE_RESULT, current.status, current.status))
        tx.lockRefund(current.id)?.takeIf { it.failureCode == null || it.failureCode == RefundSettlement.NOT_APPLIED }?.let {
            tx.updateRefund(it.copy(failureCode = RefundSettlement.LATE_RESULT, updatedAt = writer.now()))
        }
        convergence.flagReview(tx, converged, PaymentReviewReason.REFUND_MISMATCH, context)
    }

    private fun lookupQuietly(order: PaymentOrder, gateways: Gateways): PaymentSnapshot? =
        try {
            gateways.lookup?.lookup(PaymentLookupQuery(order.providerPaymentId, null, recurring = order.originType == PaymentOriginType.SUBSCRIPTION))
        } catch (e: Exception) {
            log.warn("payment refund late-result lookup failed order={} exception={}", order.id, e.javaClass.simpleName)
            null
        }

    private fun outcomeOf(refund: PaymentRefund, replayed: Boolean = false): RefundOutcome {
        val current = store.findRefund(refund.id) ?: refund
        return RefundOutcome(current, checkNotNull(store.findOrder(current.orderId)), replayed)
    }

    private fun replayed(existing: PaymentRefund, orderId: String, reason: PaymentRefundReason, amount: Long?, origin: PaymentRefundOrigin, keepSubscription: Boolean = false): PaymentRefund {
        if (existing.orderId != orderId || existing.origin != origin || existing.reasonCode != reason.name || (amount != null && existing.amount.amount != amount) || existing.keepSubscription != keepSubscription) {
            throw PaymentIdempotencyConflictException()
        }
        return existing
    }

    private fun reasonOf(code: String, forOperator: Boolean): PaymentRefundReason {
        val reason = PaymentRefundReason.parse(code)
        if (reason == null || !(if (forOperator) reason.forOperator else reason.forCustomer)) {
            throw FieldValidationException("reasonCode", "Pattern", "reasonCode is not one of the allowed refund reasons")
        }
        return reason
    }

    private companion object {
        const val OPERATOR_CLOSED = "OPERATOR_CLOSED"
        /** 창 마감 결제사가 이 답이면 돈을 잡지 않았다(유예 뒤 「진행 중」은 창만 열린 것 — [OrderExpireTaskHandler] 와 같은 판정). */
        val CAPTURE_NOT_TAKEN = setOf(ProviderPaymentStatus.IN_PROGRESS, ProviderPaymentStatus.FAILED, ProviderPaymentStatus.EXPIRED)
        const val LANDED_MESSAGE = "An earlier refund of this order went through that the screen did not show. Sync with the provider, then decide again."
    }

    private fun requirePositive(amount: Long?) {
        if (amount != null && amount <= 0) throw FieldValidationException("amount", "Positive", "amount must be positive")
    }
}
