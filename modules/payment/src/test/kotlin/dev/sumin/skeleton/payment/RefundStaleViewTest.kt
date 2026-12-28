package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 운영자 환불이 「화면이 본 주문」을 싣는다: 본 환불 가능액(`expectedRefundable` — 이 환불 전, 결제액 - 환불된 금액)이나 손님(`customerId`)이 지금 장부와 다르면 결제사를 부르지 않고 409 —
 * 옛 화면에서 누른 두 번째 환불을 서버가 직접 막는다(조회가 없는 결제사는 결제사 쪽 숫자로 막을 길이 없다).
 */
class RefundStaleViewTest {
    private val op = "op_1"

    @Test
    fun `a refund decided on a screen that showed another refundable amount is not sent`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        kit.gateway.scriptRefund(RefundScript.Approve)
        kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1"), expectedRefundable = 3000)

        // 옛 화면은 아직 3,000원이 남았다고 보여 준다
        assertFailsWith<PaymentRefundStaleViewException> {
            kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-2"), expectedRefundable = 3000)
        }
        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(1000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `a refund for another customer than the order's is not sent`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid(accountId = "acc_1")

        assertFailsWith<PaymentRefundStaleViewException> {
            kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1"), customerId = "acc_2")
        }
        assertTrue(kit.gateway.refundCalls.isEmpty())
    }

    @Test
    fun `matching values send the refund and the provider is told what should remain`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid(accountId = "acc_1")
        kit.gateway.scriptRefund(RefundScript.Approve)

        val outcome = kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1"), expectedRefundable = 3000, customerId = "acc_1")

        assertEquals(PaymentRefundStatus.SUCCEEDED, outcome.refund.status)
        assertEquals(2000, kit.gateway.refundRequests.single().expectedRemaining)
    }

    @Test
    fun `without the fields the refund behaves as before`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        kit.gateway.scriptRefund(RefundScript.Approve)

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund.status)
    }
}
