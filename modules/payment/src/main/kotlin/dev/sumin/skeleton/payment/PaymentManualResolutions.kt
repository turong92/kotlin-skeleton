package dev.sumin.skeleton.payment

import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog

/**
 * 운영자 손 마감 — **조회가 없는 결제사**에서 결제사가 끝내 답을 주지 못한 줄을, 운영자가 결제사 콘솔에서 본 결과로 장부에 적는다.
 * 결제사를 부르지 않는다(돈을 움직이지 않는다 — 이미 결제사에서 일어난 일을 기록만 한다). 조회되는 결제사는 「결제사와 맞추기」가 답이라 여기서 받지 않는다(409).
 * 모든 길은 콘솔에서 확인했다는 표시(`confirmedAtProvider`)가 있어야 하고, 행동마다 [OperatorAuditLog] 한 줄을 쓰기 트랜잭션 안에서 남긴다.
 */
class PaymentManualResolutions(
    private val store: PaymentLedgerStore,
    tasks: PaymentTasks,
    private val router: PaymentProviderRouter,
    private val convergence: PaymentConvergence,
    private val applier: PaymentRefundApplier,
    private val writer: PaymentLedgerWriter,
    private val audit: OperatorAuditLog,
) {
    private val lines = RefundLines(writer, tasks)

    /** `CONFIRMING` + `CONFIRM_UNRESOLVED` 주문을 결제됨으로 닫는다. [paidAmount] 가 주문 금액과 다르면 `MANUAL_AMOUNT_MISMATCH`. 결제 키가 장부에 없으면 [providerPaymentId] 가 있어야 한다. */
    fun resolvePaid(operatorId: String, orderId: String, paidAmount: Long, providerPaymentId: String?, confirmedAtProvider: Boolean): PaymentOrder =
        resolveOrder(operatorId, orderId, confirmedAtProvider, "payment.order.resolved-paid") { tx, order, ctx ->
            if (paidAmount != order.amount.amount) throw PaymentManualAmountMismatchException()
            val given = providerPaymentId?.trim()?.takeIf { it.isNotEmpty() }
            if (given != null && order.providerPaymentId != null && given != order.providerPaymentId) throw PaymentOrderNotClosableException()
            val key = given ?: order.providerPaymentId ?: throw FieldValidationException("providerPaymentId", "NotBlank", "providerPaymentId is required when the ledger has no payment key")
            val seen = PaymentSnapshot(key, order.id, ProviderPaymentStatus.PAID, order.amount, order.amount, method = null, paidAt = ctx.snapshotAt, refunds = emptyList())
            convergence.converge(tx, order, seen, ctx).order.also { check(it.status == PaymentOrderStatus.PAID) { "the manual resolution did not settle the order" } }
        }

    /** `CONFIRMING` + `CONFIRM_UNRESOLVED` 주문을 결제되지 않음(`FAILED`, `OPERATOR_CLOSED`)으로 닫는다. */
    fun resolveUnpaid(operatorId: String, orderId: String, confirmedAtProvider: Boolean): PaymentOrder =
        resolveOrder(operatorId, orderId, confirmedAtProvider, "payment.order.resolved-unpaid") { tx, order, ctx ->
            convergence.declined(tx, order, OPERATOR_CLOSED, ctx).order
        }

    /**
     * 결과를 모르는(`PENDING`) 환불 줄 — 주문에 `REFUND_MISMATCH` 가 찍힌 — 을 콘솔에서 본 대로 닫는다. [succeeded] 면 이뤄짐(주문에 한 번 센다), 아니면 `FAILED`(`NOT_APPLIED`).
     * 열린 줄 · 못 본 성공 표시가 더 없으면 주문의 표시를 푼다.
     */
    fun resolveRefund(operatorId: String, refundId: String, succeeded: Boolean, providerRefundId: String?, confirmedAtProvider: Boolean): RefundOutcome {
        store.requireNoOpenTransaction("PaymentManualResolutions.resolveRefund")
        // 이뤄졌다고 닫는 줄은 결제사 취소 번호를 꼭 싣는다 — 없으면 같은 환불이 웹훅 · 기록으로 다시 들어올 때 짝을 못 찾아 두 번 센다
        val cancelId = providerRefundId?.trim()?.takeIf { it.isNotEmpty() }
        if (succeeded && cancelId == null) throw FieldValidationException("providerRefundId", "NotBlank", "providerRefundId is required when the refund succeeded")
        if (!confirmedAtProvider) throw PaymentOrderCloseNeedsConfirmationException()
        val refund0 = store.findRefund(refundId) ?: throw PaymentRefundNotFoundException()
        val order0 = store.findOrder(refund0.orderId) ?: throw PaymentRefundNotFoundException()
        if (canLookUp(order0)) throw PaymentRefundNotAllowedException()
        store.inTransaction { tx ->
            val order = tx.lockOrder(order0.id) ?: throw PaymentOrderNotFoundException()
            val refund = tx.lockRefund(refundId) ?: throw PaymentRefundNotFoundException()
            if (refund.status != PaymentRefundStatus.PENDING || order.reviewReason != PaymentReviewReason.REFUND_MISMATCH) throw PaymentRefundNotAllowedException()
            val now = writer.now()
            val ctx = ConvergeContext(order.providerMode, ConvergeSource.SYNC, PaymentActor.OPERATOR, operatorId, now)
            val after = if (succeeded) {
                if (tx.listRefunds(order.id).any { it.id != refund.id && it.providerRefundId == cancelId }) {
                    throw PaymentRefundNotAllowedException("This provider refund is already in the ledger.")
                }
                if (!lines.fits(order, refund.amount)) throw PaymentManualAmountMismatchException()
                lines.succeed(tx, order, refund, cancelId, now, PaymentActor.OPERATOR, operatorId)
            } else {
                writer.transitionRefund(tx, refund, PaymentRefundStatus.FAILED, PaymentEventType.REFUND_FAILED, PaymentActor.OPERATOR, operatorId, RefundSettlement.NOT_APPLIED) {
                    it.copy(failureCode = RefundSettlement.NOT_APPLIED, completedAt = now)
                }
                order
            }
            clearIfSettled(tx, after, ctx)
            audit.record(OperatorAction(operatorId, "payment.refund.resolved", "payment-refund", refundId, mapOf("orderId" to order.id, "outcome" to if (succeeded) "SUCCEEDED" else "NOT_APPLIED")))
        }
        if (succeeded) applier.tryApply(refundId)
        return outcome(refundId, replayed = false)
    }

    /**
     * 결제사 콘솔에서 한 환불을 장부에 이뤄진 `PROVIDER` 줄로 적는다(결제사를 부르지 않는다). 같은 [key] 는 앞선 줄을 그대로 돌려준다.
     * 이미 아는 취소 번호면 `REFUND_NOT_ALLOWED`, 열린 환불이 있으면 `REFUND_IN_PROGRESS`, 환불할 수 있는 금액을 넘으면 `MANUAL_AMOUNT_MISMATCH`.
     */
    fun recordProviderRefund(
        operatorId: String, orderId: String, reasonCode: String, amount: Long, providerRefundId: String, key: IdempotencyKey, confirmedAtProvider: Boolean,
    ): RefundOutcome {
        store.requireNoOpenTransaction("PaymentManualResolutions.recordProviderRefund")
        val reason = PaymentRefundReason.parse(reasonCode)?.takeIf { it.forOperator }
            ?: throw FieldValidationException("reasonCode", "Pattern", "reasonCode is not one of the allowed refund reasons")
        if (amount <= 0) throw FieldValidationException("amount", "Positive", "amount must be positive")
        val cancelId = providerRefundId.trim().takeIf { it.isNotEmpty() } ?: throw FieldValidationException("providerRefundId", "NotBlank", "providerRefundId is required")
        if (!confirmedAtProvider) throw PaymentOrderCloseNeedsConfirmationException()
        val dedupe = PaymentOrderIds.dedupeKey(operatorId, key)
        store.findRefundByDedupeKey(dedupe)?.let { return outcome(sameRecord(it, orderId, amount, cancelId).id, replayed = true) }
        val order0 = store.findOrder(orderId) ?: throw PaymentOrderNotFoundException()
        if (canLookUp(order0)) throw PaymentRefundNotAllowedException()
        val recorded = store.inTransaction { tx ->
            val order = tx.lockOrder(orderId) ?: throw PaymentOrderNotFoundException()
            tx.findRefundByDedupeKey(dedupe)?.let { return@inTransaction sameRecord(it, orderId, amount, cancelId) to true }
            if (order.status != PaymentOrderStatus.PAID && order.status != PaymentOrderStatus.PARTIALLY_REFUNDED) throw PaymentRefundNotAllowedException()
            val listed = tx.listRefunds(orderId)
            if (listed.any { it.providerRefundId == cancelId }) throw PaymentRefundNotAllowedException("This provider refund is already in the ledger.")
            if (listed.any { it.openKey != null }) throw PaymentRefundInProgressException()
            val money = PaymentAmount(amount, order.amount.currency)
            if (!lines.fits(order, money)) throw PaymentManualAmountMismatchException()
            val now = writer.now()
            val line = PaymentRefund(
                id = lines.newRefundId(), orderId = orderId, status = PaymentRefundStatus.SUCCEEDED, origin = PaymentRefundOrigin.PROVIDER, amount = money,
                reasonCode = reason.name, openKey = null, dedupeKey = dedupe, providerRefundId = cancelId, expectedRemaining = null, requestedBy = operatorId, decidedBy = operatorId,
                failureCode = null, requestedAt = now, sentAt = null, completedAt = now, appliedAt = null, createdAt = now, updatedAt = now,
            )
            val (stored, _) = lines.addRecorded(tx, order, line, operatorId)
                ?: return@inTransaction (tx.findRefundByDedupeKey(dedupe)?.let { sameRecord(it, orderId, amount, cancelId) } ?: throw PaymentRefundInProgressException()) to true
            audit.record(OperatorAction(operatorId, "payment.refund.recorded", "payment-refund", stored.id, mapOf("orderId" to orderId)))
            stored to false
        }
        if (!recorded.second) applier.tryApply(recorded.first.id)
        return outcome(recorded.first.id, replayed = recorded.second)
    }

    /**
     * 조회 없는 주문에 줄은 모두 닫혔는데 `REFUND_MISMATCH` 만 남은 경우(표시가 찍힌 뒤 웹훅 · 늦은 응답이 줄을 닫았다)를 푼다 — 남은 표시는 다음 환불을 모두 막는다.
     * 열린 줄 · 못 본 성공 표시가 있거나 표시가 다른 이유면 `ORDER_NOT_CLOSABLE`. 칸이 막고 있던 이유는 다시 세운다.
     */
    fun clearRefundReview(operatorId: String, orderId: String, confirmedAtProvider: Boolean): PaymentOrder {
        store.requireNoOpenTransaction("PaymentManualResolutions.clearRefundReview")
        if (!confirmedAtProvider) throw PaymentOrderCloseNeedsConfirmationException()
        val order0 = store.findOrder(orderId) ?: throw PaymentOrderNotFoundException()
        if (canLookUp(order0)) throw PaymentOrderNotClosableException()
        return store.inTransaction { tx ->
            val order = tx.lockOrder(orderId) ?: throw PaymentOrderNotFoundException()
            val ctx = ConvergeContext(order.providerMode, ConvergeSource.SYNC, PaymentActor.OPERATOR, operatorId, writer.now())
            val cleared = clearIfSettled(tx, order, ctx) ?: throw PaymentOrderNotClosableException()
            audit.record(OperatorAction(operatorId, "payment.order.refund-review-cleared", "payment-order", orderId))
            cleared
        }
    }

    // --- 안쪽 ---

    private fun resolveOrder(
        operatorId: String, orderId: String, confirmedAtProvider: Boolean, action: String,
        close: (PaymentLedgerTx, PaymentOrder, ConvergeContext) -> PaymentOrder,
    ): PaymentOrder {
        store.requireNoOpenTransaction("PaymentManualResolutions.resolveOrder")
        if (!confirmedAtProvider) throw PaymentOrderCloseNeedsConfirmationException()
        val order0 = store.findOrder(orderId) ?: throw PaymentOrderNotFoundException()
        if (canLookUp(order0)) throw PaymentOrderNotClosableException()
        return store.inTransaction { tx ->
            val order = tx.lockOrder(orderId) ?: throw PaymentOrderNotFoundException()
            if (order.status != PaymentOrderStatus.CONFIRMING || order.reviewReason != PaymentReviewReason.CONFIRM_UNRESOLVED) throw PaymentOrderNotClosableException()
            val ctx = ConvergeContext(order.providerMode, ConvergeSource.SYNC, PaymentActor.OPERATOR, operatorId, writer.now())
            close(tx, order, ctx).also { audit.record(OperatorAction(operatorId, action, "payment-order", orderId)) }
        }
    }

    /** 사람이 닫은 뒤 열린 줄도, 못 본 성공 표시도 없으면 `REFUND_MISMATCH` 를 푼다 — 그 표시가 칸을 쥔 동안 찍지 못한 이유는 다시 세운다. 풀지 않았으면 null. */
    private fun clearIfSettled(tx: PaymentLedgerTx, order: PaymentOrder, ctx: ConvergeContext): PaymentOrder? {
        if (order.reviewReason != PaymentReviewReason.REFUND_MISMATCH) return null
        val listed = tx.listRefunds(order.id)
        if (listed.any { it.status == PaymentRefundStatus.PENDING || it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS }) return null
        val held = convergence.heldSince(tx, order.id, PaymentReviewReason.REFUND_MISMATCH)
        val cleared = writer.touch(tx, order, PaymentEventType.CONVERGED, ctx.actor, ctx.actorId, "REFUND_MISMATCH_CLEARED") { it.copy(reviewReason = null) }
        return if (held != null) convergence.flagReview(tx, cleared, held, ctx).order else cleared
    }

    /** 결제사 조회가 되면 사람이 아니라 「결제사와 맞추기」가 답이다. 꺼진 결제사도 물을 수 없다. */
    private fun canLookUp(order: PaymentOrder): Boolean =
        try {
            router.gateway(order.provider, PaymentLookupGateway::class)
            true
        } catch (_: PaymentCapabilityUnsupportedException) {
            false
        } catch (_: PaymentProviderNotFoundException) {
            false
        }

    private fun sameRecord(existing: PaymentRefund, orderId: String, amount: Long, cancelId: String): PaymentRefund {
        if (existing.orderId != orderId || existing.origin != PaymentRefundOrigin.PROVIDER || existing.amount.amount != amount || existing.providerRefundId != cancelId) {
            throw PaymentIdempotencyConflictException()
        }
        return existing
    }

    private fun outcome(refundId: String, replayed: Boolean): RefundOutcome {
        val refund = checkNotNull(store.findRefund(refundId))
        return RefundOutcome(refund, checkNotNull(store.findOrder(refund.orderId)), replayed)
    }

    private companion object {
        const val OPERATOR_CLOSED = "OPERATOR_CLOSED"
    }
}
