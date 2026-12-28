package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.InMemoryPaymentTasks.State
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class RefundReconcileTest {
    private val op = "op_1"
    private val settleDelay = Duration.ofMinutes(2)

    /** 환불 응답을 못 받은 줄 하나(1,000원). */
    private fun timedOut(kit: PaymentLedgerKit, script: RefundScript): PaymentRefund {
        val order = kit.paid()
        kit.gateway.scriptRefund(script)
        val outcome = kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1"))
        assertEquals(PaymentRefundStatus.PENDING, outcome.refund.status)
        return outcome.refund
    }

    private fun runSettle(kit: PaymentLedgerKit) = kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))

    @Test
    fun `a refund that timed out but was applied is settled once`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutApplied)
        kit.advance(settleDelay)

        runSettle(kit)
        runSettle(kit)

        val done = kit.store.findRefund(line.id)!!
        assertEquals(PaymentRefundStatus.SUCCEEDED, done.status)
        assertEquals("txn_1", done.providerRefundId, "the provider's own cancel, found by asking")
        assertEquals(1000, kit.order(line.orderId).refundedAmount, "counted once")
        assertEquals(1, kit.gateway.refundCalls.size, "settling asks, it never sends the refund again")
        assertEquals(1, kit.store.listRefunds(line.orderId).size, "no second line for the same cancel")
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        assertEquals(1, kit.listener.refunded.size)
    }

    @Test
    fun `a refund that timed out and was not applied is failed and the order is refundable again`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutNotApplied)
        kit.advance(settleDelay)

        runSettle(kit)

        val failed = kit.store.findRefund(line.id)!!
        assertEquals(PaymentRefundStatus.FAILED, failed.status)
        assertNull(failed.openKey)
        assertEquals(3000, kit.refunds.view(line.orderId).summary.refundableAmount)
        val again = kit.refunds.refund(op, line.orderId, "OPERATOR", 1000, IdempotencyKey("k-2"))
        assertEquals(PaymentRefundStatus.SUCCEEDED, again.refund.status)
        assertNotEquals(kit.gateway.refundCalls[0].idempotencyKey, kit.gateway.refundCalls[1].idempotencyKey, "and a new provider key")
    }

    @Test
    fun `the settle job does not run before the settle delay and a manual settle respects it too`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutNotApplied)
        kit.advance(settleDelay.minusSeconds(1))
        val lookupsBefore = kit.gateway.lookupCalls.size

        assertEquals(0, runSettle(kit))
        kit.refunds.sync(op, line.orderId)

        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(line.id)!!.status, "the request may still be on its way")
        assertEquals(lookupsBefore + 1, kit.gateway.lookupCalls.size)
        kit.advance(Duration.ofSeconds(1))
        runSettle(kit)
        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status)
    }

    @Test
    fun `a request that lands at the provider after the lookup is caught by the next refund's pre-check, and the new refund is not sent`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutAppliedLater)

        kit.gateway.applyLate() // the provider finally processes it
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, line.orderId, "OPERATOR", 500, IdempotencyKey("k-2")) }

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status, "the pre-check settled the old line first")
        assertEquals(1, kit.gateway.refundCalls.size, "the operator decided on a ledger that did not know about the first refund - nothing more is sent")
        assertEquals(1000, kit.order(line.orderId).refundedAmount)
        assertEquals(1, kit.store.listRefunds(line.orderId).size, "the refused refund leaves no line")
    }

    @Test
    fun `the refusal holds until a sync - a second click on the same screen is refused too, and the same key after the sync is sent once`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutAppliedLater)
        kit.gateway.applyLate()
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, line.orderId, "OPERATOR", 500, IdempotencyKey("k-2")) }
        assertEquals(RefundSettlement.LANDED_UNSEEN, kit.store.findRefund(line.id)!!.failureCode)

        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, line.orderId, "OPERATOR", 500, IdempotencyKey("k-2")) }
        assertEquals(1, kit.gateway.refundCalls.size, "the old screen clicked twice still sends nothing")
        assertEquals(1, kit.store.listRefunds(line.orderId).size, "the refused refund leaves no line")

        kit.advance(Duration.ofMinutes(1))
        kit.refunds.sync(op, line.orderId)
        val again = kit.refunds.refund(op, line.orderId, "OPERATOR", 500, IdempotencyKey("k-2"))

        assertEquals(PaymentRefundStatus.SUCCEEDED, again.refund.status)
        assertEquals(1500, again.order.refundedAmount)
        assertEquals(2, kit.gateway.refundCalls.size)
        assertEquals(3000 - 1500, kit.gateway.payment("pay_1")!!.remaining.amount)
    }

    @Test
    fun `a line that was closed as not applied and turns out to have landed blocks the refund being sent on top of it`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutAppliedLater)
        kit.advance(settleDelay)
        runSettle(kit)
        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status)

        kit.gateway.applyLate()
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, line.orderId, "OPERATOR", 1000, IdempotencyKey("k-2")) }

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status)
        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(1000, kit.order(line.orderId).refundedAmount)
    }

    @Test
    fun `an approval decided before a closed line turned out to have landed is not sent and the request stays for the operator`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutAppliedLater)
        kit.advance(settleDelay)
        runSettle(kit)
        val request = kit.refunds.request("acc_1", line.orderId, "DUPLICATE", 1000, IdempotencyKey("req")).refund

        kit.gateway.applyLate()
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.approve(op, request.id) }

        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(PaymentRefundStatus.REQUESTED, kit.store.findRefund(request.id)!!.status, "the operator decides again on the settled ledger")
        assertEquals(1000, kit.order(line.orderId).refundedAmount)
    }

    @Test
    fun `a provider that is still unreachable keeps the line pending and the job retrying - on the last attempt the order is flagged`() {
        val kit = PaymentLedgerKit(PaymentProperties(reconcile = PaymentProperties.Reconcile(maxAttempts = 2)))
        val line = timedOut(kit, RefundScript.TimeoutNotApplied)
        kit.advance(settleDelay)
        kit.gateway.failLookups(2)

        runSettle(kit)
        val task = kit.tasks.all(PaymentTaskTypes.REFUND_RECONCILE).single()
        assertEquals(State.PENDING, task.state)
        assertNull(kit.order(line.orderId).reviewReason)
        runSettle(kit)

        assertEquals(State.DEAD, task.state)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(line.orderId).reviewReason)
        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(line.id)!!.status, "the open line keeps the next refund out")
    }

    @Test
    fun `a console cancel that lands between the send and the settle is absorbed first, so the line is judged on the right numbers`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutNotApplied)
        kit.gateway.consoleCancel("pay_1", 700) // 장부의 1,000 과도 0 과도 다른 취소가 끼었다 — 흡수한 뒤 남은 금액은 같으니 NOT_APPLIED 로 읽힌다
        kit.advance(settleDelay)

        runSettle(kit)

        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status)
        assertEquals(700, kit.order(line.orderId).refundedAmount)
        // 줄은 맞는 숫자로 닫혔다 — 남는 표시는 장부가 몰랐던 콘솔 취소의 「못 본 환불」 표시뿐이다
        val console = kit.store.listRefunds(line.orderId).single { it.origin == PaymentRefundOrigin.PROVIDER }
        assertEquals(RefundSettlement.LANDED_UNSEEN, console.failureCode)
    }

    @Test
    fun `numbers that fit neither outcome flag the order and keep the line open for a person`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutNotApplied)
        kit.advance(settleDelay)
        val skewed = kit.gateway.lookup(PaymentLookupQuery("pay_1", null))!!.copy(remaining = PaymentAmount(1234, "KRW"))

        val result = kit.store.inTransaction { tx ->
            RefundSettlement(kit.convergence, kit.writer, kit.tasks).settle(
                tx, tx.lockOrder(line.orderId)!!, line.id, skewed, kit.time.now(),
                ConvergeContext(PaymentMode.TEST, ConvergeSource.REFUND), PaymentProperties.Refund(settleDelay = settleDelay),
            )
        }

        assertEquals(RefundSettlement.Result.MISMATCH, result)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(line.orderId).reviewReason)
        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(line.id)!!.status)
    }

    @Test
    fun `an order created under another mode is flagged and the job dies without asking`() {
        val kit = PaymentLedgerKit()
        val line = timedOut(kit, RefundScript.TimeoutNotApplied)
        kit.gateway.mode = PaymentMode.LIVE
        kit.advance(settleDelay)
        val lookups = kit.gateway.lookupCalls.size

        runSettle(kit)

        assertEquals(PaymentReviewReason.MODE_MISMATCH, kit.order(line.orderId).reviewReason)
        assertEquals(State.DEAD, kit.tasks.all(PaymentTaskTypes.REFUND_RECONCILE).single().state)
        assertEquals(lookups, kit.gateway.lookupCalls.size)
    }
}
