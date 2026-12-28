package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 번호 없이 `NOT_APPLIED` 로 닫은 환불이 늦게 결제사에서 이뤄졌을 때 — 그 줄로 되살리고(한 번만 센다), 시간 창 밖이면 결제사 쪽 취소로 넣는다. */
class RefundLateLandingTest {
    private val op = "op_1"
    private val settleDelay = Duration.ofMinutes(2)

    @Test
    fun `a closed line that lands inside the window is revived with the cancel's number and counted once`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedOn(kit, order.id)
        kit.advance(Duration.ofHours(3))
        kit.gateway.consoleCancel("pay_1", 1000) // 장부 쪽에서 보면 늦게 이뤄진 그 환불이다 - 번호를 받은 적이 없다

        kit.refunds.sync(op, order.id)
        kit.refunds.sync(op, order.id)

        val revived = kit.store.findRefund(line.id)!!
        assertEquals(PaymentRefundStatus.SUCCEEDED, revived.status)
        assertEquals("txn_1", revived.providerRefundId)
        assertEquals(1, kit.store.listRefunds(order.id).size, "no provider line for the same money")
        assertEquals(1000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `a cancel outside the window is a provider-side cancel, not our closed line`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val line = closedOn(kit, order.id)
        kit.advance(LedgerRefundConvergence.LATE_WINDOW_AFTER_CLOSE.plusMinutes(1))
        kit.gateway.consoleCancel("pay_1", 1000)

        kit.refunds.sync(op, order.id)

        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status)
        val provider = kit.store.listRefunds(order.id).single { it.id != line.id }
        assertEquals(PaymentRefundOrigin.PROVIDER, provider.origin)
        assertEquals(1000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `two closed lines of the same amount are taken latest-sent first, and the next cancel takes the earlier one`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val first = closedOn(kit, order.id, "k-1")
        kit.advance(Duration.ofMinutes(5))
        val second = closedOn(kit, order.id, "k-2")
        kit.gateway.consoleCancel("pay_1", 1000)

        kit.refunds.sync(op, order.id)

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(second.id)!!.status)
        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(first.id)!!.status)

        kit.gateway.consoleCancel("pay_1", 1000)
        kit.refunds.sync(op, order.id)

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(first.id)!!.status)
        assertEquals(2, kit.store.listRefunds(order.id).size)
        assertEquals(2000, kit.order(order.id).refundedAmount)
    }

    /** 응답을 못 받고 정산 작업이 「적용 안 됨」으로 닫은 1,000 원 줄(결제사 번호 없음). */
    private fun closedOn(kit: PaymentLedgerKit, orderId: String, key: String = "k-1"): PaymentRefund {
        kit.gateway.scriptRefund(RefundScript.TimeoutNotApplied)
        val line = kit.refunds.refund(op, orderId, "OPERATOR", 1000, IdempotencyKey(key)).refund
        kit.advance(settleDelay)
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        val closed = kit.store.findRefund(line.id)!!
        assertEquals(PaymentRefundStatus.FAILED, closed.status)
        assertNull(closed.providerRefundId)
        return closed
    }
}
