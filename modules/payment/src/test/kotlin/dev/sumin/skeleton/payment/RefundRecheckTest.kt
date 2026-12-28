package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `payment-refund-recheck` — 「적용 안 됨」으로 닫은 환불을 정해진 지연(기본 3시간 · 24시간) 뒤에 다시 물어, 늦게 이뤄졌으면 그 줄을 되살린다. */
class RefundRecheckTest {
    private val op = "op_1"
    private val recheck = setOf(PaymentTaskTypes.REFUND_RECHECK)

    /** 결제사가 받았지만 응답을 못 받았고, 정산 작업이 「적용 안 됨」으로 닫은 1,000 원 줄 — 결제사 쪽 적용은 [ScriptedGateway.applyLate] 까지 미뤄져 있다. */
    private fun closedButPending(kit: PaymentLedgerKit, orderId: String): PaymentRefund {
        kit.gateway.scriptRefund(RefundScript.TimeoutAppliedLater)
        val line = kit.refunds.refund(op, orderId, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        kit.advance(kit.properties.refund.settleDelay)
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status)
        return line
    }

    @Test
    fun `a closed refund that lands afterwards is found by the first recheck and counted once`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedButPending(kit, order.id)
        kit.gateway.applyLate()

        kit.advance(Duration.ofHours(3))
        assertEquals(1, kit.runTasks(recheck))

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status)
        assertEquals(1000, kit.order(order.id).refundedAmount)
        assertEquals(1, kit.store.listRefunds(order.id).size)
        assertEquals(RefundSettlement.LANDED_UNSEEN, kit.store.findRefund(line.id)!!.failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason, "a revived line waits for a person's sync")
    }

    @Test
    fun `a refund that lands after the first recheck is found by the one a day later`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedButPending(kit, order.id)
        kit.advance(Duration.ofHours(3))
        kit.runTasks(recheck)
        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status)

        kit.gateway.applyLate()
        kit.advance(Duration.ofHours(21))
        assertEquals(1, kit.runTasks(recheck))

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status)
        assertEquals(1000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `a recheck later than the window that pairs a late cancel with its line is refused at startup`() {
        PaymentProperties.Refund(recheckAfter = listOf(Duration.ofHours(3), LedgerRefundConvergence.LATE_WINDOW_AFTER_CLOSE))
        assertFailsWith<IllegalArgumentException> { PaymentProperties.Refund(recheckAfter = listOf(Duration.ofHours(3), Duration.ofHours(72))) }
    }

    @Test
    fun `a recheck whose lookup fails is retried and marks nothing`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        closedButPending(kit, order.id)
        kit.gateway.failLookups(1)

        kit.advance(Duration.ofHours(3))
        kit.runTasks(recheck)

        assertNull(kit.order(order.id).reviewReason)
        assertEquals(0, kit.order(order.id).refundedAmount)
        val tried = kit.tasks.all(PaymentTaskTypes.REFUND_RECHECK).filter { it.attempts > 0 }
        assertEquals(listOf(1), tried.map { it.attempts }, "the failed recheck ran once")
        assertTrue(tried.single() in kit.tasks.pending(PaymentTaskTypes.REFUND_RECHECK), "and waits to be tried again")
    }

    @Test
    fun `a sync that already revived the line leaves the recheck nothing to count`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedButPending(kit, order.id)
        kit.gateway.applyLate()
        kit.refunds.sync(op, order.id)
        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status)

        kit.advance(Duration.ofHours(24))
        kit.runTasks(recheck)

        assertEquals(1000, kit.order(order.id).refundedAmount)
        assertEquals(1, kit.store.listRefunds(order.id).size)
        assertEquals(2000, kit.gateway.payment("pay_1")!!.remaining.amount)
    }
}
