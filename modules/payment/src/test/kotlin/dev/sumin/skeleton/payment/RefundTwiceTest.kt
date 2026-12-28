package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.FakePushGateway
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import dev.sumin.skeleton.payment.web.AdminRefundResponse
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 닫힌 환불을 보고 운영자가 같은 금액을 다시 보냈는데, 닫힌 줄도 결제사에서 이뤄져 있었다 — 고객에게 두 번 나갔을 수 있다.
 * 장부의 합은 결제사와 맞으므로 남은 금액 대조로는 드러나지 않는다: 되살린 줄에 `REFUNDED_TWICE` 를 달고 주문을 `REFUND_MISMATCH` 로 세운다.
 */
class RefundTwiceTest {
    private val op = "op_1"

    @Test
    fun `a closed line that lands after the same amount was sent again is marked as refunded twice`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        val closed = closedOn(kit, order.id)
        kit.advance(Duration.ofMinutes(10))
        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-2")) // 「환불 안 됨」을 보고 다시 보냈다
        kit.gateway.consoleCancel("pay_1", 1000) // 닫았던 그 환불도 결제사에서 이뤄져 있었다

        kit.refunds.sync(op, order.id)

        val revived = kit.store.findRefund(closed.id)!!
        assertEquals(PaymentRefundStatus.SUCCEEDED, revived.status)
        assertEquals(RefundSettlement.REFUNDED_TWICE, AdminRefundResponse.of(revived).failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)
        assertEquals(2000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `the mark is not cleared by automatic matching - only a sync pressed after it was marked`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        closedOn(kit, order.id)
        kit.advance(Duration.ofMinutes(10))
        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-2"))
        kit.gateway.consoleCancel("pay_1", 1000)
        kit.refunds.sync(op, order.id)

        kit.advance(Duration.ofMinutes(1))
        convergeAs(kit, order.id, ConvergeSource.WEBHOOK)
        convergeAs(kit, order.id, ConvergeSource.RECONCILE)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)

        kit.refunds.sync(op, order.id)
        assertNull(kit.order(order.id).reviewReason)
    }

    @Test
    fun `two partial refunds of the same amount sent on purpose are not marked as twice`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-0")) // 먼저 하나가 끝났다
        kit.advance(Duration.ofMinutes(10))
        val closed = closedOn(kit, order.id)
        kit.advance(Duration.ofHours(3))
        kit.gateway.consoleCancel("pay_1", 1000)

        kit.refunds.sync(op, order.id)

        val revived = kit.store.findRefund(closed.id)!!
        assertEquals(PaymentRefundStatus.SUCCEEDED, revived.status)
        assertEquals(RefundSettlement.LANDED_UNSEEN, revived.failureCode, "revived, but not counted as twice")
        assertEquals(2000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `an approval webhook for a closed line takes the same judgement`() {
        val push = FakePushGateway()
        val kit = PaymentLedgerKit(push = push)
        val t0 = Instant.parse("2026-10-13T10:00:00Z")
        val usd = { amount: Long -> PaymentAmount(amount, "USD") }
        val created = kit.orders.create(CreateOrderCommand("acc_1", "cheer", "cheer-3000", IdempotencyKey("o1"), provider = "paddle")).order
        val txn = checkNotNull(kit.order(created.id).providerPaymentId)
        val feed = { event: PushedPaymentEvent ->
            kit.deliver(push.delivery(event), token = null, provider = "paddle")
            kit.runWebhooks()
            kit.runTasks(setOf(PaymentTaskTypes.ORDER_FULFIL, PaymentTaskTypes.REFUND_APPLY))
        }
        feed(PushedPayment("evt_1", t0, txn, usd(499), 40, t0, ourOrderId = created.id, items = listOf(PushedItem("pri_cheer-3000", 1))))
        push.refundScript = FakePushGateway.RefundScript.PENDING_APPROVAL
        val first = kit.refunds.refund(op, created.id, "OPERATOR", 100, IdempotencyKey("r1")).refund
        push.decide(txn, "adj_s1", "rejected")
        feed(PushedRefund("evt_2", t0.plusSeconds(60), PushedRefundKind.REFUND, "adj_s1", txn, PushedRefundStatus.REJECTED, usd(100)))
        kit.advance(Duration.ofMinutes(10))
        push.refundScript = FakePushGateway.RefundScript.APPROVED
        kit.refunds.refund(op, created.id, "OPERATOR", 100, IdempotencyKey("r2")) // 거절을 보고 다시 보냈다

        feed(PushedRefund("evt_3", t0.plusSeconds(900), PushedRefundKind.REFUND, "adj_s1", txn, PushedRefundStatus.APPROVED, usd(100))) // 거절됐다던 첫 환불이 승인됐다

        val revived = kit.store.findRefund(first.id)!!
        assertEquals(PaymentRefundStatus.SUCCEEDED, revived.status)
        assertEquals(RefundSettlement.REFUNDED_TWICE, revived.failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(created.id).reviewReason)
    }

    private fun convergeAs(kit: PaymentLedgerKit, orderId: String, source: ConvergeSource) {
        val snapshot = kit.gateway.lookup(PaymentLookupQuery("pay_1", null))!!
        kit.store.inTransaction { tx -> kit.convergence.converge(tx, tx.lockOrder(orderId)!!, snapshot, ConvergeContext(PaymentMode.TEST, source)) }
    }

    /** 응답을 못 받고 정산 작업이 「적용 안 됨」으로 닫은 1,000 원 줄(결제사 번호 없음). */
    private fun closedOn(kit: PaymentLedgerKit, orderId: String, key: String = "k-1"): PaymentRefund {
        kit.gateway.scriptRefund(RefundScript.TimeoutNotApplied)
        val line = kit.refunds.refund(op, orderId, "OPERATOR", 1000, IdempotencyKey(key)).refund
        kit.advance(Duration.ofMinutes(2))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        val closed = kit.store.findRefund(line.id)!!
        assertEquals(PaymentRefundStatus.FAILED, closed.status)
        return closed
    }
}
