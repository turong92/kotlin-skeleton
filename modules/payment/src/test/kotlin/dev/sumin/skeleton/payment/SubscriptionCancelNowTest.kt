package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.PaymentProperties.Subscription.PlanChange.Charge
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.ConfirmScript
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 중도 해지에서 깨지면 사고 나는 것: 환불 합계가 낸 돈을 못 넘는다 · 두 번 눌러도 환불은 한 번 · 갱신 과금 중에는 막힌다 · 정책이 닫혔으면 아무것도 안 바뀐다. 메모리 저장소 + 빌링 대역. */
class SubscriptionCancelNowTest {
    private fun newKit(usage: SubscriptionUsageCheck = SubscriptionUsageCheck.NEVER_USED) = PaymentLedgerKit(
        properties = PaymentProperties(
            webhook = PaymentProperties.Webhook(pathToken = PaymentLedgerKit.WEBHOOK_TOKEN),
            subscription = PaymentProperties.Subscription(enabled = true, planChange = PaymentProperties.Subscription.PlanChange(true, Charge.PRORATED_DIFFERENCE, 0)),
        ),
        usage = usage,
    )

    private fun PaymentLedgerKit.active(country: String? = "KR"): PaymentSubscription {
        val id = subscriptions.start("acc_1", "basic", IdempotencyKey("k1"), country).subscription.id
        return subscriptions.activate("acc_1", id, mapOf("authKey" to "auth_1"))
    }

    private fun PaymentLedgerKit.sub(id: String) = checkNotNull(store.findSubscription(id))

    @Test
    fun `cancelling in the middle of the period ends the subscription at once, refunds the unused rest minus the penalty through the ledger and removes the billing key`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(10))
        val preview = kit.cancellations.preview("acc_1", active.id)
        assertTrue(preview.quote.open)

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        assertEquals(preview.quote.refund, result.quote.refund, "nothing moved between the preview and the press")
        assertTrue(result.quote.refund in 2_100..2_500, "about 20 of 30 days of 3,900 minus 10%, was ${result.quote.refund}")
        val ended = kit.sub(active.id)
        assertEquals(SubscriptionStatus.ENDED, ended.status)
        assertEquals(SubscriptionEndReason.USER_CANCELED_NOW, ended.endReason)
        assertNull(ended.activeKey)
        assertEquals(result.quote.refund, kit.gateway.refundCalls.single().amount.amount)
        val order = kit.store.listSubscriptionOrders(active.id, 5).single()
        assertEquals(result.quote.refund, kit.order(order.id).refundedAmount)
        assertEquals(listOf(CancelRefundStatus.SUCCEEDED), result.refunds.map { it.status })
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_REVOKE))
        assertEquals(1, kit.gateway.revokeCalls.size)
        assertNull(kit.sub(active.id).billingToken)
    }

    @Test
    fun `inside seven days every payment of the period comes back in full and the total never passes what was paid`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(1))
        kit.planChanges.change("acc_1", active.id, "plus", 9_999, IdempotencyKey("chg-1"))
        kit.runTasks(setOf(PaymentTaskTypes.ORDER_FULFIL))
        val paid = kit.store.listSubscriptionOrders(active.id, 5).sumOf { it.paidAmount ?: it.amount.amount }
        assertEquals(2, kit.store.listSubscriptionOrders(active.id, 5).size)

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        assertTrue(result.quote.withdrawal)
        assertEquals(paid, result.quote.refund)
        assertEquals(paid, kit.gateway.refundCalls.sumOf { it.amount.amount })
        kit.store.listSubscriptionOrders(active.id, 5).forEach { assertEquals(PaymentOrderStatus.REFUNDED, kit.order(it.id).status) }
        assertEquals(SubscriptionEndReason.USER_CANCELED_NOW, kit.sub(active.id).endReason, "the full refund of the first payment does not rewrite why it ended")
    }

    @Test
    fun `money already refunded on the period's payment is not paid back a second time`() {
        val kit = newKit()
        val active = kit.active()
        val order = kit.store.listSubscriptionOrders(active.id, 5).single()
        kit.refunds.refund("op_1", order.id, "OPERATOR", 1_000, IdempotencyKey("op-1"))
        kit.time.advance(Duration.ofDays(1))

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        assertEquals(2_900, result.quote.refund)
        assertEquals(3_900, kit.order(order.id).refundedAmount)
        assertEquals(PaymentOrderStatus.REFUNDED, kit.order(order.id).status)
    }

    @Test
    fun `pressing again sends no second refund and answers the same`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(10))

        val first = kit.cancellations.cancelNow("acc_1", active.id)
        val second = kit.cancellations.cancelNow("acc_1", active.id)

        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(first.quote.refund, second.quote.refund)
        assertEquals(first.refunds.map { it.orderId to it.amount }, second.refunds.map { it.orderId to it.amount })
        assertEquals(first.quote.refund, kit.order(first.refunds.single().orderId).refundedAmount)
    }

    @Test
    fun `a renewal charge that is still unanswered blocks the cancel and nothing changes`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.set(checkNotNull(active.currentPeriodEnd).plusSeconds(1))
        kit.gateway.script(ConfirmScript.TimeoutApplied())
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_RENEW))

        assertFailsWith<PaymentSubscriptionChargeInProgressException> { kit.cancellations.cancelNow("acc_1", active.id) }

        assertEquals(SubscriptionStatus.ACTIVE, kit.sub(active.id).status)
        assertEquals(0, kit.gateway.refundCalls.size)
    }

    @Test
    fun `a country whose policy keeps the mid-term cancel closed gets no preview amount and a refusal`() {
        val kit = newKit()
        val active = kit.active(country = null)

        assertEquals(false, kit.cancellations.preview("acc_1", active.id).quote.open)
        assertFailsWith<PaymentSubscriptionCancelNotAllowedException> { kit.cancellations.cancelNow("acc_1", active.id) }

        assertEquals(SubscriptionStatus.ACTIVE, kit.sub(active.id).status)
        assertEquals(0, kit.gateway.refundCalls.size)
    }

    @Test
    fun `somebody else's subscription looks like none`() {
        val kit = newKit()
        val active = kit.active()

        assertFailsWith<PaymentSubscriptionNotFoundException> { kit.cancellations.preview("acc_2", active.id) }
        assertFailsWith<PaymentSubscriptionNotFoundException> { kit.cancellations.cancelNow("acc_2", active.id) }
    }

    @Test
    fun `the app can say it was used and the withdrawal then does not apply`() {
        val kit = newKit(usage = SubscriptionUsageCheck { _, _, _ -> true })
        val active = kit.active()
        kit.time.advance(Duration.ofDays(1))

        val quote = kit.cancellations.preview("acc_1", active.id).quote

        assertEquals(false, quote.withdrawal)
        assertTrue(quote.refund < 3_900)
    }

    @Test
    fun `a refund the provider could not be asked about is sent by the retry task exactly once`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(1))
        kit.gateway.failLookups(1)

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        assertEquals(listOf(CancelRefundStatus.NOT_SENT), result.refunds.map { it.status })
        assertEquals(SubscriptionStatus.ENDED, kit.sub(active.id).status)
        assertEquals(0, kit.gateway.refundCalls.size)

        kit.time.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND))
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND))

        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(3_900, kit.order(result.refunds.single().orderId).refundedAmount)
    }

    @Test
    fun `an earlier refund that turns out to have gone through is not refunded again on top - the cancel refund waits and goes out after a person syncs`() {
        val kit = newKit()
        val active = kit.active()
        val order = kit.store.listSubscriptionOrders(active.id, 5).single()
        kit.gateway.scriptRefund(RefundScript.TimeoutAppliedLater)
        assertEquals(PaymentRefundStatus.PENDING, kit.refunds.refund("op_1", order.id, "OPERATOR", 1_000, IdempotencyKey("op-k")).refund.status)
        kit.gateway.applyLate() // 결과를 모르던 1,000 원은 실은 나갔다
        kit.time.advance(Duration.ofDays(1))

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        // 해지 금액은 1,000 원을 모르는 장부로 셈했다 — 보내지 않고 작업이 기다린다(운영자가 맞추면 금액을 다시 셈해 보낸다)
        assertEquals(listOf(CancelRefundStatus.NOT_SENT), result.refunds.map { it.status })
        assertEquals(SubscriptionStatus.ENDED, kit.sub(active.id).status)
        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(1_000, kit.order(order.id).refundedAmount)
        assertEquals(RefundSettlement.LANDED_UNSEEN, kit.store.listRefunds(order.id).single().failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)

        kit.time.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND))
        assertEquals(1, kit.gateway.refundCalls.size, "the cancel task does not send while the order is held for a person")

        kit.refunds.sync("op_2", order.id)
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND))

        assertEquals(2, kit.gateway.refundCalls.size, "after the sync the cancel task sends the customer's share")
        assertTrue(kit.order(order.id).refundedAmount in 1_001..3_900)
        assertEquals(kit.gateway.payment(kit.order(order.id).providerPaymentId!!)!!.remaining.amount, 3_900 - kit.order(order.id).refundedAmount)
    }

    @Test
    fun `a held cancel refund whose task dies is not lost - the reason comes back when the refund mark is cleared`() {
        val kit = newKit()
        val active = kit.active()
        val order = kit.store.listSubscriptionOrders(active.id, 5).single()
        kit.gateway.scriptRefund(RefundScript.TimeoutAppliedLater)
        kit.refunds.refund("op_1", order.id, "OPERATOR", 1_000, IdempotencyKey("op-k"))
        kit.gateway.applyLate()
        kit.time.advance(Duration.ofDays(1))
        kit.cancellations.cancelNow("acc_1", active.id)

        kit.time.advance(Duration.ofHours(1))
        repeat(12) { kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND)) }
        assertEquals(1, kit.tasks.dead(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND).size)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason, "the refund mark still holds the column")

        kit.refunds.sync("op_2", order.id)

        assertEquals(PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED, kit.order(order.id).reviewReason, "the unsent cancel refund is raised again when the refund mark goes")
        assertEquals(1, kit.gateway.refundCalls.size)
    }

    @Test
    fun `a refund that can never go out is shown as failed at once, flagged for review, and not retried`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(1))
        kit.gateway.mode = PaymentMode.LIVE // 결제는 TEST 로 했다 - 모드가 어긋난 주문은 환불을 보내지 않는다

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        assertEquals(listOf(CancelRefundStatus.FAILED), result.refunds.map { it.status })
        assertEquals(PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED, kit.order(result.refunds.single().orderId).reviewReason)
        assertEquals(0, kit.gateway.refundCalls.size)
        kit.time.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND)) // 영구 실패라 작업이 다시 던지지 않는다
        assertEquals(0, kit.gateway.refundCalls.size)
    }

    @Test
    fun `when the retry task is dead the orders that never got a refund are flagged for review`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(1))
        kit.gateway.failLookups(1)
        val result = kit.cancellations.cancelNow("acc_1", active.id)
        assertEquals(null, kit.order(result.refunds.single().orderId).reviewReason)

        kit.cancelRefund.onDead(PaymentTaskRun(PaymentTaskTypes.SUBSCRIPTION_CANCEL_REFUND, active.id, 12, 12))

        assertEquals(PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED, kit.order(result.refunds.single().orderId).reviewReason)
    }

    @Test
    fun `a refund the provider declines is reported and the subscription stays ended`() {
        val kit = newKit()
        val active = kit.active()
        kit.time.advance(Duration.ofDays(1))
        kit.gateway.scriptRefund(RefundScript.Decline())

        val result = kit.cancellations.cancelNow("acc_1", active.id)

        assertEquals(listOf(CancelRefundStatus.FAILED), result.refunds.map { it.status })
        assertEquals(SubscriptionStatus.ENDED, kit.sub(active.id).status)
        assertEquals(1, kit.gateway.refundCalls.size)
        assertEquals(PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED, kit.order(result.refunds.single().orderId).reviewReason)
    }
}
