package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 결제 뒤 다시 조회(`paid-recheck`) — 웹훅이 없거나 꺼진, 조회되는 결제사의 결제된 주문을 지급 뒤 정해진 때마다 결제사에 다시 묻는다.
 * 결제사 콘솔에서 직접 취소 · 환불한 것이 「결제사와 맞추기」를 누르지 않아도 장부에 들어온다(같은 맞추기 함수 — 줄 · 표시가 같다).
 */
class PaidRecheckTest {
    private fun properties(enabled: Boolean = true, webhook: Boolean = true, after: List<Duration> = listOf(Duration.ofHours(24), Duration.ofHours(72), Duration.ofHours(168))) =
        PaymentProperties(
            webhook = PaymentProperties.Webhook(enabled = webhook, pathToken = PaymentLedgerKit.WEBHOOK_TOKEN),
            subscription = PaymentProperties.Subscription(enabled = true),
            paidRecheck = PaymentProperties.PaidRecheck(enabled = enabled, after = after),
        )

    /** 조회는 되고 웹훅은 없는 결제사(`nohook`, 카카오페이 · 네이버페이 모양)로 결제까지 끝난 3,000원 주문(결제 키 `pay_h`). */
    private fun paidWithoutWebhook(properties: PaymentProperties = properties()): Triple<PaymentLedgerKit, ScriptedGateway, PaymentOrder> {
        val inner = ScriptedGateway(providerId = "nohook")
        val kit = PaymentLedgerKit(properties = properties, extraGateways = listOf(NoWebhookGateway(inner)))
        val created = kit.orders.create(CreateOrderCommand("acc_1", "cheer", "cheer-3000", IdempotencyKey("key-h"), 1, provider = "nohook")).order
        inner.authenticate("pay_h", created.id, created.amount)
        val paid = kit.orders.confirm("acc_1", created.id, "pay_h", created.amount)
        check(paid.status == PaymentOrderStatus.PAID) { "setup: ${paid.status}" }
        return Triple(kit, inner, paid)
    }

    private fun PaymentLedgerKit.rechecks() = tasks.all(PaymentTaskTypes.PAID_RECHECK)

    private fun PaymentLedgerKit.runRechecks(after: Duration) {
        advance(after)
        runTasks(setOf(PaymentTaskTypes.PAID_RECHECK))
    }

    @Test
    fun `a full cancel made in the provider console lands like a sync does`(): Unit = run {
        val (kit, inner, order) = paidWithoutWebhook()
        val cancel = inner.consoleCancel("pay_h", 3000)

        kit.runRechecks(Duration.ofHours(24))

        val line = kit.store.listRefunds(order.id).single()
        assertEquals(PaymentRefundOrigin.PROVIDER, line.origin)
        assertEquals(PaymentRefundStatus.SUCCEEDED, line.status)
        assertEquals(cancel.providerRefundId, line.providerRefundId)
        val after = kit.order(order.id)
        assertEquals(3000, after.refundedAmount)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, after.reviewReason, "the operator still sees a refund nobody here sent")
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        assertEquals(PaymentOrderStatus.REFUNDED, kit.order(order.id).status)
        assertEquals(1, kit.listener.refunded.size)
    }

    @Test
    fun `a partial console refund lands and the order stays partially refunded`(): Unit = run {
        val (kit, inner, order) = paidWithoutWebhook()
        inner.consoleCancel("pay_h", 1000)

        kit.runRechecks(Duration.ofHours(24))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))

        val after = kit.order(order.id)
        assertEquals(1000, after.refundedAmount)
        assertEquals(PaymentOrderStatus.PARTIALLY_REFUNDED, after.status)
        assertEquals(1, kit.store.listRefunds(order.id).size)
    }

    @Test
    fun `an order still paid at the provider is left as it was`(): Unit = run {
        val (kit, inner, order) = paidWithoutWebhook()
        val before = inner.lookupCalls.size

        kit.runRechecks(Duration.ofHours(24))

        assertEquals(1, inner.lookupCalls.size - before, "one lookup for the round")
        val after = kit.order(order.id)
        assertEquals(PaymentOrderStatus.PAID, after.status)
        assertNull(after.reviewReason)
        assertTrue(kit.store.listRefunds(order.id).isEmpty())
        assertTrue(kit.review.flagged.isEmpty())
    }

    @Test
    fun `a failed lookup waits for the next round without an alert`(): Unit = run {
        val (kit, inner, order) = paidWithoutWebhook()
        inner.failLookups(1)
        inner.consoleCancel("pay_h", 1000)

        kit.runRechecks(Duration.ofHours(24))

        assertTrue(kit.store.listRefunds(order.id).isEmpty())
        assertTrue(kit.review.flagged.isEmpty(), "no alert for a provider that did not answer")
        assertTrue(kit.tasks.dead(PaymentTaskTypes.PAID_RECHECK).isEmpty())
        assertEquals(2, kit.tasks.pending(PaymentTaskTypes.PAID_RECHECK).size, "the failed round is not retried; the next two rounds remain")

        kit.runRechecks(Duration.ofHours(48))

        assertEquals(1000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `switched off means no recheck work`(): Unit = run {
        val (kit, _, _) = paidWithoutWebhook(properties(enabled = false))

        assertTrue(kit.rechecks().isEmpty())
    }

    @Test
    fun `a provider whose webhooks are on is not rechecked, one whose webhooks are off is`(): Unit = run {
        val withHooks = PaymentLedgerKit(properties = properties())
        withHooks.paid()
        assertTrue(withHooks.rechecks().isEmpty())

        val hooksOff = PaymentLedgerKit(properties = properties(webhook = false))
        hooksOff.paid()
        assertEquals(3, hooksOff.rechecks().size)
    }

    @Test
    fun `each order is asked once per configured round and the rounds are capped`(): Unit = run {
        val (kit, inner, order) = paidWithoutWebhook()
        assertEquals(listOf(24L, 72L, 168L), kit.rechecks().map { Duration.between(order.paidAt, it.task.runAt).toHours() })
        val before = inner.lookupCalls.size

        kit.runRechecks(Duration.ofDays(30))
        kit.runTasks(setOf(PaymentTaskTypes.PAID_RECHECK))

        assertEquals(3, inner.lookupCalls.size - before, "one provider call per round")
        assertFailsWith<IllegalArgumentException> { PaymentProperties.PaidRecheck(enabled = true, after = List(6) { Duration.ofHours(it + 1L) }) }
        assertFailsWith<IllegalArgumentException> { PaymentProperties.PaidRecheck(enabled = true, after = listOf(Duration.ZERO)) }
    }

    @Test
    fun `an order fulfilled days late gets its past rounds as one task now`(): Unit = run {
        val (kit, _, order) = paidWithoutWebhook()
        val earlier = kit.rechecks().size
        kit.advance(Duration.ofDays(4))

        kit.store.inTransaction { kit.paidRecheck.schedule(order) }

        val late = kit.rechecks().drop(earlier).map { it.task.runAt }
        assertEquals(listOf(kit.time.now(), order.paidAt!!.plus(Duration.ofHours(168))), late)
    }
}

/** 조회는 되고 웹훅은 없는 결제사 — 승인 · 결제창 · 환불 · 조회만 넘긴다. */
internal class NoWebhookGateway(
    val inner: ScriptedGateway,
) : PaymentConfirmGateway by inner, PaymentCheckoutGateway by inner, PaymentRefundGateway by inner, PaymentLookupGateway by inner {
    override val providerId: String get() = inner.providerId
    override val mode: PaymentMode get() = inner.mode
    override val supportedCurrencies: Set<String> get() = inner.supportedCurrencies
    override val supportedCountries: Set<String> get() = inner.supportedCountries
    override fun minimumAmount(currency: String): Long? = inner.minimumAmount(currency)
}
