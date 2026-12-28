package dev.sumin.skeleton.payment

import org.slf4j.LoggerFactory

/**
 * 스펙 §6.1 의 4 · 5 — 결제사의 취소 목록과 장부의 환불 줄을 맞춘다. [PaymentConvergence] 가 결제 쪽을 맞춘 뒤 부른다(주문 줄 락 안, 몇 번 불려도 결과가 같다).
 *
 * **결제를 받았다고 말하는 스냅샷만 읽는다**(`PAID` · `PARTIALLY_REFUNDED` · `REFUNDED`) — 실패 · 진행 중 스냅샷의 금액은 환불에 대해 아무것도 말하지 않는다.
 * 4. 장부에 없는 결제사 취소: 금액이 같은 `PENDING` 환불(결제사 번호가 아직 없는 것)이 있으면 그 줄을 `SUCCEEDED`, 번호 없이 `NOT_APPLIED` 로 닫은 줄이 시간 창 안에 있으면([closedFor]) 그 줄을 되살리고,
 *    없으면 `origin=PROVIDER` 줄을 새로. 되살린 줄이 닫혀 있는 동안 같은 금액이 또 나갔으면 `REFUNDED_TWICE` + `REFUND_MISMATCH`([RefundLines.revive]).
 *    넘치게 되는 취소(합이 결제액 초과 · 통화가 다름)는 반영하지 않고 `REFUND_MISMATCH`.
 * 5. 끝으로 `결제액 - 성공한 환불의 합` 이 결제사의 남은 금액과 다르면 `REFUND_MISMATCH` — 단, 스냅샷을 얻은 **뒤에** 바뀐 환불 줄이 있으면 스냅샷이 낡았을 수 있어 건너뛴다.
 *    같으면 앞서 찍힌 `REFUND_MISMATCH` 는 풀리지만 **풀리지 않은 줄을 화면에서 지우지는 않는다**: 사람이 누른 「결제사와 맞추기」([ConvergeSource.SYNC])이거나,
 *    그 주문에 `PENDING` 환불 줄이 없고 결제사가 요청과 다른 금액을 취소한 표시([RefundSettlement.RESULT_MISMATCH])를 단 줄도 늦게 도착한 성공 응답의 표시([RefundSettlement.LATE_RESULT])를 단 줄도 없을 때만 푼다.
 *    **단 결제사가 접수했다고 답한 줄([RefundSettlement.PROVIDER_PENDING])이 `PENDING` 으로 남아 있으면 사람이 누른 맞추기도 풀지 않는다**(그 줄의 출구는 기한 뒤 `sync` 의 `NOT_APPLIED`).
 *
 * 결제사의 취소 목록은 먼저 걸러 읽는다: 거래 키는 [LedgerValues.code](응답 경로와 같은 함수)를 통과하는 것만(앞뒤 공백은 떼서 저장), 같은 키는 하나, 금액 0 인 취소는 버린다.
 * 버려진 것이 있으면 로그 한 줄(값은 싣지 않는다) — 장부가 못 받은 취소는 남은 금액 대조에서 `REFUND_MISMATCH` 로 드러난다.
 */
class LedgerRefundConvergence(
    private val writer: PaymentLedgerWriter,
    tasks: PaymentTasks,
    review: PaymentReviewNotifier = PaymentReviewNotifier.NONE,
) : PaymentRefundConvergence {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lines = RefundLines(writer, tasks)
    private val flags = PaymentReviewFlags(writer, review)
    private val supply = SupplyWork(tasks)

    override fun converge(tx: PaymentLedgerTx, order: PaymentOrder, snapshot: PaymentSnapshot, context: ConvergeContext): PaymentOrder {
        if (!RefundLines.received(snapshot) || !order.status.isPaidFamily) return order
        var current = order
        val existing = tx.listRefunds(order.id)
        val staleSnapshot = context.snapshotAt?.let { at -> existing.any { !it.updatedAt.isBefore(at) } } ?: false
        val known = existing.mapNotNull { it.providerRefundId }.toMutableSet()
        var unmatchedPending = existing.firstOrNull { it.status == PaymentRefundStatus.PENDING && it.providerRefundId == null }
        // 결제사가 접수할 때 거래 번호를 준 우리 줄(Paddle 의 검토 중 환불) - 번호가 같은 취소가 이뤄졌다면 그 줄이 이뤄진 것이다
        val numbered = existing.filter { it.status == PaymentRefundStatus.PENDING && it.providerRefundId != null }.associateBy { it.providerRefundId }
        // 우리가 `FAILED` 로 닫은 줄의 번호로 결제사가 이뤄진 취소를 말한다 - 결제사 말대로 줄을 되살린다
        val closed = existing.filter { it.status == PaymentRefundStatus.FAILED && it.providerRefundId != null }.associateBy { it.providerRefundId }
        // 번호를 받지 못한 채 「적용 안 됨」으로 닫은 줄 - 결제사 취소를 시간 창으로 짝짓는다([closedFor])
        val unnumberedClosed = existing.filter { it.status == PaymentRefundStatus.FAILED && it.providerRefundId == null && it.failureCode == RefundSettlement.NOT_APPLIED && it.sentAt != null }.toMutableList()
        for (cancel in usable(order.id, snapshot.refunds).filter { it.providerRefundId !in known || it.providerRefundId in numbered || it.providerRefundId in closed }.sortedBy { it.at }) {
            if (cancel.chargeback) {
                // 앞선 걸음이 이 번호로 줄을 옮겼을 수 있다 - 새로 읽고, 같은 이의의 경고 · 차지백은 한 줄로 접는다
                if (tx.listRefunds(order.id).any { it.providerRefundId == cancel.providerRefundId }) continue
                if (lines.foldChargeback(tx, order.id, cancel.providerRefundId, cancel.amount, cancel.warning)) {
                    known += cancel.providerRefundId
                    continue
                }
            }
            if (!lines.fits(current, cancel.amount)) return flags.flag(tx, current, PaymentReviewReason.REFUND_MISMATCH, context)
            closed[cancel.providerRefundId]?.let { dead ->
                if (!dead.amount.sameAs(cancel.amount)) return flags.flag(tx, current, PaymentReviewReason.REFUND_MISMATCH, context)
                current = lines.revive(tx, current, dead, flags, context)
                continue
            }
            numbered[cancel.providerRefundId]?.let { own ->
                if (!own.amount.sameAs(cancel.amount)) return flags.flag(tx, current, PaymentReviewReason.REFUND_MISMATCH, context)
                current = lines.succeed(tx, current, own, cancel.providerRefundId, cancel.at, context.actor, context.actorId)
                continue
            }
            val match = unmatchedPending?.takeIf { it.amount.sameAs(cancel.amount) }
            val late = if (match == null && !cancel.chargeback) closedFor(cancel, unnumberedClosed) else null
            current = when {
                match != null -> {
                    unmatchedPending = null
                    lines.succeed(tx, current, match, cancel.providerRefundId, cancel.at, context.actor, context.actorId)
                }
                late != null -> {
                    unnumberedClosed -= late
                    lines.revive(tx, current, late, flags, context, cancel.providerRefundId)
                }
                else -> lines.addFromProvider(tx, current, cancel, flags, context)
            }
            known += cancel.providerRefundId
        }
        return checkRemaining(tx, current, snapshot, context, staleSnapshot, SupplyWork.unapplied(existing))
    }

    /**
     * 장부가 모르는 취소가 번호 없이 `NOT_APPLIED` 로 닫은 우리 줄의 늦은 적용인가 — 금액이 같고, 취소 시각이 [LATE_WINDOW_BEFORE_SEND] 보내기 전 ~ 닫은 뒤 [LATE_WINDOW_AFTER_CLOSE] 안이면 그 줄이다.
     * 여럿이면 가장 늦게 보낸 줄(앞선 줄들은 다음 취소가 차례로 데려간다). 창 밖이면 null — 결제사 관리 화면의 취소(`PROVIDER` 줄)로 넣는다. 차지백은 부르지 않는다.
     */
    private fun closedFor(cancel: ProviderRefund, candidates: List<PaymentRefund>): PaymentRefund? =
        candidates.filter { line ->
            val sentAt = line.sentAt ?: return@filter false
            val closedAt = line.completedAt ?: line.updatedAt
            line.amount.sameAs(cancel.amount) && !cancel.at.isBefore(sentAt.minus(LATE_WINDOW_BEFORE_SEND)) && !cancel.at.isAfter(closedAt.plus(LATE_WINDOW_AFTER_CLOSE))
        }.maxByOrNull { it.sentAt!! }

    private fun usable(orderId: String, cancels: List<ProviderRefund>): List<ProviderRefund> {
        val usable = cancels
            .mapNotNull { cancel -> LedgerValues.code(cancel.providerRefundId)?.let { cancel.copy(providerRefundId = it) } }
            .distinctBy { it.providerRefundId }
            .filter { it.amount.amount > 0 }
        if (usable.size != cancels.size) log.warn("payment provider cancels were skipped order={} skipped={}", orderId, cancels.size - usable.size)
        return usable
    }

    private fun checkRemaining(
        tx: PaymentLedgerTx, order: PaymentOrder, snapshot: PaymentSnapshot, context: ConvergeContext, staleSnapshot: Boolean, unappliedBefore: List<String>,
    ): PaymentOrder {
        if (RefundLines.remainingAgrees(order, snapshot)) {
            // 운영자가 못 본 환불 성공 · 두 번 나간 환불의 줄 표시는 표시된 뒤에 사람이 누른 맞추기만 지운다(검토 이유 칸과 상관없이) — 그 줄을 방금 되살린 맞추기는 사람이 아직 표시를 보지 못했다
            if (context.source == ConvergeSource.SYNC) reviewLandings(tx, order, context)
            val lines = tx.listRefunds(order.id)
            // 표시가 남은 줄이 있는데 칸에 REFUND_MISMATCH 가 없다 — 되살릴 때 칸을 쥐었던 이유가 그 뒤 풀렸다. 칸이 비었으면(또는 지급 쪽 이유면) 다시 세운다(다른 돈 쪽 이유가 쥐고 있으면 그대로 — 경보는 되살릴 때 나갔다)
            if (order.reviewReason != PaymentReviewReason.REFUND_MISMATCH) {
                return if (lines.any { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS }) flags.flag(tx, order, PaymentReviewReason.REFUND_MISMATCH, context) else order
            }
            // 결제사가 접수했다고 답한 줄이 열려 있으면 사람이 누른 맞추기도 표시를 풀지 않는다 — 풀면 주문이 「확인 필요」에서 사라지고 줄은 열린 채 다음 환불을 막는다(닫는 길은 sync 의 기한 뒤 NOT_APPLIED)
            if (lines.any { it.status == PaymentRefundStatus.PENDING && it.failureCode == RefundSettlement.PROVIDER_PENDING }) return order
            if (lines.any { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS }) return order
            // 사람이 봐야 하는 이상(풀리지 않은 PENDING 줄 · 다른 금액의 취소 · 늦게 도착한 성공 응답)은 사람이 누른 맞추기만 푼다
            if (context.source != ConvergeSource.SYNC && lines.any { it.status == PaymentRefundStatus.PENDING || it.failureCode == RefundSettlement.RESULT_MISMATCH || it.failureCode == RefundSettlement.LATE_RESULT }) return order
            val held = flags.heldSince(tx, order.id, PaymentReviewReason.REFUND_MISMATCH)
            val cleared = writer.touch(tx, order, PaymentEventType.CONVERGED, context.actor, context.actorId, "REFUND_MISMATCH_CLEARED") { it.copy(reviewReason = null) }
            // 표시가 칸을 쥔 동안 찍지 못한 이유(보내지 못한 해지 환불 등)는 칸이 비는 이 트랜잭션에서 다시 세운다 — 안 세우면 그 일은 아무 표시 없이 사라진다
            val released = held?.let { flags.flag(tx, cleared, it, context) } ?: cleared
            // 돈 이유가 칸을 차지한 동안 죽은 지급 · 회수는 표시를 남기지 못했다 — 칸이 비는 이 트랜잭션에서 다시 넣는다. 사람이 누른 맞추기는 끝에서 스스로 다시 넣는다(겹쳐 넣지 않는다)
            if (context.source != ConvergeSource.SYNC) {
                supply.requeueFulfil(released)
                supply.requeueApply(tx, unappliedBefore)
            }
            return released
        }
        if (staleSnapshot) return order
        return flags.flag(tx, order, PaymentReviewReason.REFUND_MISMATCH, context)
    }

    /**
     * 사람이 누른 맞추기: 스냅샷을 얻기 **전에** 찍힌 줄 표시([RefundSettlement.UNREVIEWED_LANDINGS])를 확인한 것으로 바꾼다 — `LANDED_UNSEEN` 은 지우고 `REFUNDED_TWICE` 는 [RefundSettlement.REFUNDED_TWICE_REVIEWED], `CHARGEBACK_WARNING_UNSEEN` 은 `CHARGEBACK_WARNING` 으로 남긴다.
     * 줄마다 주문 이력 한 줄(`CONVERGED`, `REFUND_LANDING_REVIEWED`, 누른 사람 · 환불 줄 id). 지운 표시는 나중의 다른 `REFUND_MISMATCH` 의 자동 풀림을 막지 않는다.
     */
    private fun reviewLandings(tx: PaymentLedgerTx, order: PaymentOrder, context: ConvergeContext) {
        val at = context.snapshotAt ?: return
        tx.listRefunds(order.id).filter { it.failureCode in RefundSettlement.UNREVIEWED_LANDINGS && at.isAfter(it.updatedAt) }.forEach { line ->
            val reviewed = when (line.failureCode) {
                RefundSettlement.REFUNDED_TWICE -> RefundSettlement.REFUNDED_TWICE_REVIEWED
                RefundLines.CHARGEBACK_WARNING_UNSEEN -> RefundLines.CHARGEBACK_WARNING
                else -> null
            }
            tx.updateRefund(line.copy(failureCode = reviewed, updatedAt = writer.now()))
            tx.appendEvent(writer.event(order.id, PaymentEventType.CONVERGED, context.actor, context.actorId, LANDING_REVIEWED, order.status, order.status, line.id))
        }
    }

    companion object {
        /** 이력의 `provider_code`: 사람이 누른 맞추기가 환불 줄의 표시(못 본 성공 · 두 번 나감)를 확인했다. */
        const val LANDING_REVIEWED = "REFUND_LANDING_REVIEWED"

        /** 결제사와 우리 시계의 어긋남. */
        val LATE_WINDOW_BEFORE_SEND: java.time.Duration = java.time.Duration.ofMinutes(1)

        /** 닫은 뒤 늦게 적용된 환불을 우리 줄로 알아보는 기한 — 재조회 작업의 마지막(24시간)보다 넉넉하다. */
        val LATE_WINDOW_AFTER_CLOSE: java.time.Duration = java.time.Duration.ofDays(2)
    }
}
