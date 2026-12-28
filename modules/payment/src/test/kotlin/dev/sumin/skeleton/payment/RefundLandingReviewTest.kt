package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 운영자가 본 장부에 없던 환불 성공(닫혔던 줄이 되살아남 · 두 번 나감)은 줄에 표시를 남기고, 표시된 **뒤에** 사람이 누른 맞추기가 지울 때까지 새 환불을 막는다.
 * 검토 이유 칸을 다른 돈 쪽 이유가 쥐고 있어도 같다 — 막는 것은 줄의 표시이고 경보는 칸과 상관없이 나간다.
 */
class RefundLandingReviewTest {
    private val op = "op_1"
    private val recheck = setOf(PaymentTaskTypes.REFUND_RECHECK)

    @Test
    fun `a line revived by the recheck before the screen is used refuses the first click until a sync`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedOn(kit, order.id, RefundScript.TimeoutAppliedLater)
        kit.gateway.applyLate()
        kit.advance(Duration.ofHours(3))
        kit.runTasks(recheck) // 운영자가 화면을 불러온 뒤 재조회가 먼저 되살렸다

        assertEquals(RefundSettlement.LANDED_UNSEEN, kit.store.findRefund(line.id)!!.failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-2")) }
        assertEquals(1, kit.gateway.refundCalls.size, "the old screen's decision is not sent")

        kit.advance(Duration.ofMinutes(1))
        kit.refunds.sync(op, order.id)
        assertNull(kit.store.findRefund(line.id)!!.failureCode, "a sync pressed after the mark reviews it")
        assertNull(kit.order(order.id).reviewReason)

        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-3"))
        assertEquals(2, kit.gateway.refundCalls.size)
    }

    @Test
    fun `a refund made in the provider console blocks the old screen's same refund until a sync`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        kit.gateway.consoleCancel("pay_1", 1000) // 다른 운영자가 콘솔에서 같은 민원으로 환불했다 — 장부를 연 화면에는 없다
        kit.advance(Duration.ofMinutes(1))

        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1")) }
        assertEquals(0, kit.gateway.refundCalls.size, "the old screen's decision is not sent on top of the console refund")
        val added = kit.store.listRefunds(order.id).single { it.origin == PaymentRefundOrigin.PROVIDER }
        assertEquals(RefundSettlement.LANDED_UNSEEN, added.failureCode)
        assertEquals(1000, kit.order(order.id).refundedAmount)

        kit.advance(Duration.ofMinutes(1))
        kit.refunds.sync(op, order.id)
        assertNull(kit.store.findRefund(added.id)!!.failureCode, "a sync pressed after the mark reviews it")
        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-2"))
        assertEquals(1, kit.gateway.refundCalls.size)
    }

    @Test
    fun `a console refund that a pressed sync brings in is marked too and the next sync clears it`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        kit.gateway.consoleCancel("pay_1", 1000)
        kit.advance(Duration.ofMinutes(1))

        kit.refunds.sync(op, order.id) // 운영자 A 가 맞추기를 눌렀다 — 앞서 옛 화면을 연 운영자 B 는 그 줄을 보지 못했다
        val added = kit.store.listRefunds(order.id).single { it.origin == PaymentRefundOrigin.PROVIDER }
        assertEquals(RefundSettlement.LANDED_UNSEEN, added.failureCode, "the sync that brought the line in does not clear its own mark")
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1")) }
        assertEquals(0, kit.gateway.refundCalls.size)

        kit.advance(Duration.ofMinutes(1))
        kit.refunds.sync(op, order.id)
        assertNull(kit.store.findRefund(added.id)!!.failureCode)
    }

    @Test
    fun `a twice-refunded line blocks the next refund and alerts even when another money reason holds the review column`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val closed = closedOn(kit, order.id, RefundScript.TimeoutNotApplied)
        holdColumn(kit, order.id, PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED)
        kit.advance(Duration.ofMinutes(10))
        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-2")) // 「환불 안 됨」을 보고 직접 다시 보냈다
        kit.gateway.consoleCancel("pay_1", 1000) // 닫았던 그 환불도 결제사에서 이뤄져 있었다
        kit.advance(Duration.ofHours(3))
        kit.runTasks(recheck)

        assertEquals(RefundSettlement.REFUNDED_TWICE, kit.store.findRefund(closed.id)!!.failureCode)
        assertEquals(PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED, kit.order(order.id).reviewReason, "the column keeps the earlier reason")
        assertTrue(order.id to PaymentReviewReason.REFUND_MISMATCH in kit.review.flagged, "the alert goes out regardless of the column")
        val callsBefore = kit.gateway.refundCalls.size
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, order.id, "OPERATOR", 500, IdempotencyKey("k-3")) }
        assertEquals(callsBefore, kit.gateway.refundCalls.size)

        kit.advance(Duration.ofMinutes(1))
        kit.refunds.sync(op, order.id)
        assertEquals(RefundSettlement.REFUNDED_TWICE_REVIEWED, kit.store.findRefund(closed.id)!!.failureCode)
        kit.refunds.refund(op, order.id, "OPERATOR", 500, IdempotencyKey("k-4"))
        assertEquals(callsBefore + 1, kit.gateway.refundCalls.size)
    }

    @Test
    fun `two closed lines that both land late are counted as twice by when the ledger learned it`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val first = closedOn(kit, order.id, RefundScript.TimeoutNotApplied, "k-1")
        kit.advance(Duration.ofMinutes(10))
        val second = closedOn(kit, order.id, RefundScript.TimeoutNotApplied, "k-2") // 「환불 안 됨」을 보고 다시 보냈고 또 닫혔다
        // 결제사가 두 취소를 늦게 보여 준다 - 적힌 시각은 각각 보낸 직후다
        kit.gateway.consoleCancel("pay_1", 1000, at = first.sentAt!!.plusSeconds(1))
        kit.gateway.consoleCancel("pay_1", 1000, at = second.sentAt!!.plusSeconds(1))

        kit.refunds.sync(op, order.id)

        assertEquals(2000, kit.order(order.id).refundedAmount)
        assertEquals(RefundSettlement.REFUNDED_TWICE, kit.store.findRefund(second.id)!!.failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)
    }

    @Test
    fun `when the reason that held the column goes away, the next matching raises the refund mark again while a line is still marked`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedOn(kit, order.id, RefundScript.TimeoutAppliedLater)
        holdColumn(kit, order.id, PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED)
        kit.gateway.applyLate()
        kit.advance(Duration.ofHours(3))
        kit.runTasks(recheck)
        assertEquals(RefundSettlement.LANDED_UNSEEN, kit.store.findRefund(line.id)!!.failureCode)
        // 칸을 쥔 이유가 다른 길로 풀렸다
        kit.store.inTransaction { tx -> kit.writer.touch(tx, tx.lockOrder(order.id)!!, PaymentEventType.CONVERGED, PaymentActor.OPERATOR, op, "TEST_CLEARED") { it.copy(reviewReason = null) } }

        val snapshot = kit.gateway.lookup(PaymentLookupQuery("pay_1", null))!!
        kit.store.inTransaction { tx -> kit.convergence.converge(tx, tx.lockOrder(order.id)!!, snapshot, ConvergeContext(PaymentMode.TEST, ConvergeSource.RECONCILE)) }

        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)
    }

    private fun holdColumn(kit: PaymentLedgerKit, orderId: String, reason: PaymentReviewReason) {
        kit.store.inTransaction { tx -> kit.convergence.flagReview(tx, tx.lockOrder(orderId)!!, reason, ConvergeContext(PaymentMode.TEST, ConvergeSource.RECONCILE)) }
        assertEquals(reason, kit.order(orderId).reviewReason)
    }

    /** 응답을 못 받고 정산 작업이 「적용 안 됨」으로 닫은 1,000 원 줄(결제사 번호 없음). */
    private fun closedOn(kit: PaymentLedgerKit, orderId: String, script: RefundScript, key: String = "k-1"): PaymentRefund {
        kit.gateway.scriptRefund(script)
        val line = kit.refunds.refund(op, orderId, "OPERATOR", 1000, IdempotencyKey(key)).refund
        kit.advance(kit.properties.refund.settleDelay)
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        val closed = kit.store.findRefund(line.id)!!
        assertEquals(PaymentRefundStatus.FAILED, closed.status)
        return closed
    }
}
