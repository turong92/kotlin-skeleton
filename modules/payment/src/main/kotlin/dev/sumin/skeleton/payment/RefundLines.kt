package dev.sumin.skeleton.payment

import dev.sumin.skeleton.common.id.SortableIds
import java.time.Instant

/**
 * 환불 줄이 `SUCCEEDED` 가 되는 **유일한 길** — 결제사 응답으로도, 조회 맞추기로도, 결제사 관리 화면의 취소를 발견해도 여기를 지난다.
 * 호출하는 쪽이 주문 줄을 잠그고 다시 읽은 값을 넘긴다. 주문의 `refunded_amount` · 상태를 같은 트랜잭션에서 올리고 회수 작업을 넣는다.
 *
 * 이력은 둘이다: 환불 줄의 것(`REFUND_SUCCEEDED` · 결제사 취소를 발견했으면 `REFUND_SYNCED`, `from/to` 는 환불 줄의 상태)과 주문이 움직인 것(`CONVERGED`,
 * `providerCode=REFUND_LANDED`, `refundId` 포함, `from/to` 는 주문의 상태).
 */
internal class RefundLines(private val writer: PaymentLedgerWriter, private val tasks: PaymentTasks, private val ids: SortableIds = SortableIds.system) {
    /** 결제사 쪽 총액 기준(`paid_amount`, 없으면 청구액)으로 [amount] 를 더 환불해도 넘치지 않는가. */
    fun fits(order: PaymentOrder, amount: PaymentAmount): Boolean =
        amount.normalizedCurrency == order.amount.normalizedCurrency && order.refundedAmount + amount.amount <= baseOf(order)

    /** `PENDING` 줄이 결제사에서 이뤄졌다 — [providerRefundId] 는 그 취소의 거래 키. */
    fun succeed(tx: PaymentLedgerTx, order: PaymentOrder, refund: PaymentRefund, providerRefundId: String?, at: Instant, actor: PaymentActor, actorId: String?): PaymentOrder {
        val done = writer.transitionRefund(tx, refund, PaymentRefundStatus.SUCCEEDED, PaymentEventType.REFUND_SUCCEEDED, actor, actorId) {
            // 접수 표시(PROVIDER_PENDING)는 PENDING 일 때만 뜻이 있다. 다른 표시(RESULT_MISMATCH)는 사람이 본 이력이라 남긴다
            it.copy(providerRefundId = providerRefundId, completedAt = at, failureCode = it.failureCode.takeUnless { code -> code == RefundSettlement.PROVIDER_PENDING })
        }
        return landed(tx, order, done, actor, actorId)
    }

    /**
     * `FAILED` 로 닫았던 줄을 결제사가 이뤄졌다고 알려 왔다 - 줄을 `SUCCEEDED` 로 되살리고 주문에 반영한다([landed] 와 같은 길: 환불된 금액 · 상태 · 회수 작업).
     * 호출하는 쪽이 번호 · 금액이 같고 [fits] 임을 확인한다. 줄의 닫힘 표시(`NOT_APPLIED` · `LATE_RESULT` 등)는 지운다. 이미 `SUCCEEDED` 인 줄에는 부르지 않는다(한 번만 센다).
     * 번호 없이 닫힌 줄을 시간 창으로 짝지었으면 [providerRefundId] 로 그 취소의 번호를 박는다(같은 취소가 다음 맞추기에서 다시 짝지어지지 않게).
     * 되살린 줄에는 표시를 남기고 주문에 `REFUND_MISMATCH` 를 찍는다(칸을 다른 이유가 쥐고 있어도 경보는 낸다): 이 줄이 닫혀 있는 동안 같은 금액이 또 나갔으면([sentAgain]) [RefundSettlement.REFUNDED_TWICE],
     * 아니면 [RefundSettlement.LANDED_UNSEEN] — 닫힌 줄을 보고 내린 결정(옛 화면)이 돈을 또 보내지 않게, 사람이 누른 맞추기가 표시를 지울 때까지 새 환불을 막는다. 되살리는 길(맞추기 · 재조회 · 웹훅)이 모두 이 판정을 지난다.
     * 단 그 줄을 보낸 요청의 응답이 되살리면([ConvergeContext.answeringRefundId]) 운영자가 방금 낸 요청의 결과라 `LANDED_UNSEEN` 은 달지 않는다(두 번이면 그래도 `REFUNDED_TWICE`).
     * `completed_at` 은 결제사가 적은 취소 시각이 아니라 **장부가 이뤄졌다고 안 때**(지금)다 — 다른 줄의 [sentAgain] 판정이 이 시각을 본다.
     */
    fun revive(
        tx: PaymentLedgerTx, order: PaymentOrder, line: PaymentRefund, flags: PaymentReviewFlags, context: ConvergeContext, providerRefundId: String? = line.providerRefundId,
    ): PaymentOrder {
        val twice = sentAgain(line, tx.listRefunds(order.id))
        val answered = context.answeringRefundId == line.id
        val mark = when {
            twice -> RefundSettlement.REFUNDED_TWICE
            answered -> null
            else -> RefundSettlement.LANDED_UNSEEN
        }
        val done = writer.reviveRefund(tx, line, context.actor, context.actorId, RefundSettlement.LATE_RESULT_APPLIED) {
            it.copy(failureCode = mark, completedAt = writer.now(), providerRefundId = providerRefundId)
        }
        val landed = landed(tx, order, done, context.actor, context.actorId)
        return if (mark == null) landed else flags.flag(tx, landed, PaymentReviewReason.REFUND_MISMATCH, context, alertWhenHeld = true)
    }

    /**
     * 닫힌 [line] 을 보고 같은 금액을 다시 보냈는가 — 같은 금액의 다른 `SUCCEEDED` · `PENDING` 줄(차지백 제외)이 [line] 보다 늦게 보냈거나,
     * 먼저 보냈어도 이뤄졌다고 안 때(`completed_at`, 모르면 아직)가 [line] 을 보낸 뒤다. 그 전에 끝난 같은 금액의 부분 환불은 일부러 두 번 나눈 것이라 세지 않는다.
     * 되살린 줄의 `completed_at` 은 되살린 때라([revive]) 둘 다 닫혔다가 늦게 이뤄진 두 줄도 뒤의 것이 두 번으로 잡힌다.
     */
    private fun sentAgain(line: PaymentRefund, all: List<PaymentRefund>): Boolean {
        val sentAt = line.sentAt ?: return false
        return all.any { other ->
            other.id != line.id && (other.status == PaymentRefundStatus.SUCCEEDED || other.status == PaymentRefundStatus.PENDING) &&
                other.reasonCode != PaymentRefundReason.CHARGEBACK.name && other.amount.sameAs(line.amount) &&
                (other.sentAt?.isAfter(sentAt) == true || other.completedAt?.isAfter(sentAt) ?: true)
        }
    }

    /**
     * 장부가 모르는 결제사 취소를 `origin=PROVIDER` 줄 하나로 넣는다. 같은 취소는 두 번 들어가지 못한다(`(order_id, provider_refund_id)` 유니크).
     * 차지백이면([ProviderRefund.chargeback]) 사유 `CHARGEBACK` - 경고에서 온 줄은 [isWarning] 으로 가른다(같은 이의의 차지백이 와도 두 번 세지 않는다).
     * 모든 줄(콘솔 환불 · 짝짓기 창 밖의 늦은 취소 · 차지백, 사람이 누른 맞추기가 넣은 줄도)에 「못 본 환불」 표시를 달고 주문에 `REFUND_MISMATCH` 를 찍는다(칸을 다른 이유가 쥐고 있어도 경보) —
     * 경고 줄은 [CHARGEBACK_WARNING_UNSEEN], 나머지는 [RefundSettlement.LANDED_UNSEEN]. 운영자가 본 장부에는 그 돈이 없었으니, 그 장부를 보고 내린 결정(옛 화면의 같은 환불)이 돈을 또 보내지 않게
     * 표시된 **뒤에** 사람이 누른 맞추기가 표시를 지울 때까지 새 환불을 막는다([revive] 와 같은 규칙). 줄을 넣은 맞추기는 그 줄을 지우지 못한다(줄의 `updated_at` 이 스냅샷보다 늦다).
     * [unseen] 이 false 면(스토어 · 조회 능력이 없는 결제사 - 서버가 환불을 보낼 수도, 맞추기로 표시를 지울 수도 없다) 표시도 `REFUND_MISMATCH` 도 달지 않는다.
     */
    fun addFromProvider(tx: PaymentLedgerTx, order: PaymentOrder, cancel: ProviderRefund, flags: PaymentReviewFlags, context: ConvergeContext, unseen: Boolean = true): PaymentOrder {
        val now = writer.now()
        val mark = if (!unseen) null else if (cancel.chargeback && cancel.warning) CHARGEBACK_WARNING_UNSEEN else RefundSettlement.LANDED_UNSEEN
        val line = PaymentRefund(
            id = newRefundId(), orderId = order.id, status = PaymentRefundStatus.SUCCEEDED, origin = PaymentRefundOrigin.PROVIDER, amount = cancel.amount,
            reasonCode = (if (cancel.chargeback) PaymentRefundReason.CHARGEBACK else PaymentRefundReason.PROVIDER_CONSOLE).name, openKey = null, dedupeKey = null,
            providerRefundId = cancel.providerRefundId, expectedRemaining = null, requestedBy = null, decidedBy = null,
            failureCode = mark, requestedAt = cancel.at, sentAt = null, completedAt = cancel.at, appliedAt = null, createdAt = now, updatedAt = now,
        )
        // 락 안에서 이미 아는 취소는 걸러 넣으므로 여기서 거절되면 버그다 — 던져서 되돌린다
        val stored = checkNotNull(writer.createRefund(tx, line, PaymentEventType.REFUND_SYNCED, PaymentActor.PROVIDER)) { "the provider cancel could not be recorded as a refund line" }
        val landed = landed(tx, order, stored, PaymentActor.PROVIDER, null)
        if (!unseen) return landed
        return flags.flag(tx, landed, PaymentReviewReason.REFUND_MISMATCH, context, alertWhenHeld = true)
    }

    /** 운영자가 결제사 콘솔에서 본 환불을 [line](이뤄진 `PROVIDER` 줄)으로 적고 주문에 반영한다. 유니크가 무시하면(같은 키 · 같은 번호가 먼저 들어왔다) null — 아무것도 세지 않았다. */
    fun addRecorded(tx: PaymentLedgerTx, order: PaymentOrder, line: PaymentRefund, operatorId: String): Pair<PaymentRefund, PaymentOrder>? {
        val stored = writer.createRefund(tx, line, PaymentEventType.REFUND_SYNCED, PaymentActor.OPERATOR, operatorId) ?: return null
        return stored to landed(tx, order, stored, PaymentActor.OPERATOR, operatorId)
    }

    /**
     * 차지백 한 건이 **이미 센 이의**(같은 금액의 경고 ↔ 차지백)인가 - 웹훅 기록과 결제사 맞추기가 함께 쓰는 단 하나의 규칙이다. 맞으면 true(새 줄을 넣지 않는다).
     * 경고 줄에 차지백이 접히면 줄을 그 차지백의 번호로 옮긴다(경고가 나중에 되돌려져도 차지백이 살아 있으면 줄은 그대로여야 한다). 차지백이 먼저 있던 줄에 경고가 오면 그대로 둔다.
     */
    fun foldChargeback(tx: PaymentLedgerTx, orderId: String, providerRefundId: String, amount: PaymentAmount, warning: Boolean): Boolean {
        val other = tx.listRefunds(orderId).firstOrNull {
            it.reasonCode == PaymentRefundReason.CHARGEBACK.name && it.origin == PaymentRefundOrigin.PROVIDER && it.status == PaymentRefundStatus.SUCCEEDED &&
                it.amount.sameAs(amount) && isWarning(it) != warning
        } ?: return false
        // 아직 못 본 경고 줄이면 차지백 줄이 되어도 「못 본 환불」 표시는 남긴다
        val mark = RefundSettlement.LANDED_UNSEEN.takeIf { other.failureCode == CHARGEBACK_WARNING_UNSEEN }
        if (!warning) tx.updateRefund(other.copy(providerRefundId = providerRefundId, failureCode = mark, updatedAt = writer.now()))
        return true
    }

    /**
     * 이뤄졌던 환불 줄이 결제사 증거로 되돌려졌다(차지백 분쟁에서 이김) - 줄은 `REVERSED`, 주문의 환불된 금액에서 빠지고 상태가 `PARTIALLY_REFUNDED`/`PAID` 로 간다([PaymentOrderTransitions] 의 증거 길).
     * 지급(이용권) · 끝난 구독은 되살리지 않는다 - 운영자가 판단한다.
     */
    fun reverse(tx: PaymentLedgerTx, order: PaymentOrder, line: PaymentRefund): PaymentOrder {
        writer.transitionRefund(tx, line, PaymentRefundStatus.REVERSED, PaymentEventType.CHARGEBACK_REVERSED, PaymentActor.PROVIDER, null, PaymentRefundReason.CHARGEBACK.name)
        // 차지백이 이뤄진 시각(completedAt)은 그대로 둔다 - 되돌림 시각은 이력(CHARGEBACK_REVERSED)에 있다
        val refunded = (order.refundedAmount - line.amount.amount).coerceAtLeast(0)
        val to = if (refunded <= 0) PaymentOrderStatus.PAID else PaymentOrderStatus.PARTIALLY_REFUNDED
        return writer.reverseByProviderEvidence(tx, order, to, PaymentEventType.CONVERGED, PaymentActor.PROVIDER, "REFUND_REVERSED", line.id) { it.copy(refundedAmount = refunded) }
    }

    private fun landed(tx: PaymentLedgerTx, order: PaymentOrder, line: PaymentRefund, actor: PaymentActor, actorId: String?): PaymentOrder {
        val refunded = order.refundedAmount + line.amount.amount
        val to = if (refunded >= baseOf(order)) PaymentOrderStatus.REFUNDED else PaymentOrderStatus.PARTIALLY_REFUNDED
        val changed = writer.transition(tx, order, to, PaymentEventType.CONVERGED, actor, actorId, LANDED, line.id) { it.copy(refundedAmount = refunded) }
        tasks.enqueue(PaymentTask(PaymentTaskTypes.REFUND_APPLY, line.id))
        if (to == PaymentOrderStatus.REFUNDED) {
            closeRequests(tx, order.id)
            writer.discounts?.restore(tx, order.id)   // 전액 환불 - 쓴 쿠폰을 돌려준다(부분 환불은 복원 없음)
        }
        return changed
    }

    /** 주문이 전액 환불됐다 — 열려 있던 본인의 요청은 더 물을 것이 없다. 거절도 거둠도 아니라 `WITHDRAWN` + 이유 [ORDER_REFUNDED] 로 닫는다(이력의 행위자는 시스템). */
    private fun closeRequests(tx: PaymentLedgerTx, orderId: String) {
        tx.listRefunds(orderId).filter { it.status == PaymentRefundStatus.REQUESTED }.forEach {
            writer.transitionRefund(tx, it, PaymentRefundStatus.WITHDRAWN, PaymentEventType.REFUND_WITHDRAWN, PaymentActor.SYSTEM, null, ORDER_REFUNDED) { request ->
                request.copy(failureCode = ORDER_REFUNDED, completedAt = writer.now())
            }
        }
    }

    fun newRefundId(): String = ids.newId("rfd_")

    /**
     * 사람이 확인했다: [ConvergeContext.snapshotAt] **전에** 찍힌 줄 표시([RefundSettlement.UNREVIEWED_LANDINGS])를 확인한 것으로 바꾼다 — `LANDED_UNSEEN` 은 지우고 `REFUNDED_TWICE` 는 [RefundSettlement.REFUNDED_TWICE_REVIEWED], `CHARGEBACK_WARNING_UNSEEN` 은 `CHARGEBACK_WARNING` 으로 남긴다.
     * 줄마다 주문 이력 한 줄(`CONVERGED`, [LedgerRefundConvergence.LANDING_REVIEWED], 누른 사람 · 환불 줄 id). 지운 표시는 나중의 다른 `REFUND_MISMATCH` 의 자동 풀림을 막지 않는다.
     * 부르는 곳: 사람이 누른 맞추기, 조회 없는 주문의 `clear-refund-review`.
     */
    fun reviewLandings(tx: PaymentLedgerTx, order: PaymentOrder, context: ConvergeContext) {
        val at = context.snapshotAt ?: return
        tx.listRefunds(order.id).filter { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS && at.isAfter(it.updatedAt) }.forEach { line ->
            val reviewed = when (line.failureCode) {
                RefundSettlement.REFUNDED_TWICE -> RefundSettlement.REFUNDED_TWICE_REVIEWED
                CHARGEBACK_WARNING_UNSEEN -> CHARGEBACK_WARNING
                else -> null
            }
            tx.updateRefund(line.copy(failureCode = reviewed, updatedAt = writer.now()))
            tx.appendEvent(writer.event(order.id, PaymentEventType.CONVERGED, context.actor, context.actorId, LedgerRefundConvergence.LANDING_REVIEWED, order.status, order.status, line.id))
        }
    }

    companion object {
        /** 주문 이력(`CONVERGED`)의 `provider_code`: 이 환불 줄이 주문에 반영됐다. */
        const val LANDED = "REFUND_LANDED"

        /** 열려 있던 요청 줄의 `failure_code` · 이력의 `provider_code`: 요청이 닫히기 전에 주문이 전액 환불됐다(결제사 관리 화면의 취소 등). */
        const val ORDER_REFUNDED = "ORDER_REFUNDED"

        /** 환불 줄의 `failure_code`: 차지백 **경고**에서 온 줄 - 이어서 같은 금액의 차지백이 와도 같은 이의라 두 번 세지 않는다. */
        const val CHARGEBACK_WARNING = "CHARGEBACK_WARNING"

        /** [CHARGEBACK_WARNING] 줄에 「못 본 환불」 표시가 붙은 것 — 사람이 누른 맞추기가 [CHARGEBACK_WARNING] 으로 돌린다(경고라는 구분은 남는다). */
        const val CHARGEBACK_WARNING_UNSEEN = "CHARGEBACK_WARNING_UNSEEN"

        /** 차지백 줄이 경고에서 왔는가(표시가 붙었든 아니든). */
        fun isWarning(line: PaymentRefund): Boolean = line.failureCode == CHARGEBACK_WARNING || line.failureCode == CHARGEBACK_WARNING_UNSEEN

        fun baseOf(order: PaymentOrder): Long = order.paidAmount ?: order.amount.amount

        /** 결제사가 "결제를 받았다"고 말하는 스냅샷인가 — 환불에 대해 말하는 것은 이런 스냅샷뿐이다. */
        fun received(snapshot: PaymentSnapshot): Boolean =
            snapshot.status == ProviderPaymentStatus.PAID || snapshot.status == ProviderPaymentStatus.PARTIALLY_REFUNDED || snapshot.status == ProviderPaymentStatus.REFUNDED

        /** 결제사의 남은 금액이 장부의 남은 금액(`결제액 - 성공한 환불의 합`)과 같은가. 환불 전 확인 · 맞추기 · 정산이 같은 판정을 쓴다. */
        fun remainingAgrees(order: PaymentOrder, snapshot: PaymentSnapshot): Boolean =
            snapshot.remaining.amount == baseOf(order) - order.refundedAmount && snapshot.remaining.normalizedCurrency == order.amount.normalizedCurrency
    }
}
