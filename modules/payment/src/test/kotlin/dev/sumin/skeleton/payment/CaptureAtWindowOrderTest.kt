package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.InMemoryPaymentTasks.State
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 결제창이 끝나는 순간 돈이 잡히는 결제사(`captures-at-window-providers`) - 선점한 적 없는 `PENDING` 도 돈이 움직였을 수 있다. */
class CaptureAtWindowOrderTest {
    private val ttl = Duration.ofMinutes(30)
    private val grace = Duration.ofHours(1)
    private val expire = setOf(PaymentTaskTypes.ORDER_EXPIRE)

    private fun kit() = PaymentLedgerKit(
        properties = PaymentProperties(
            webhook = PaymentProperties.Webhook(pathToken = PaymentLedgerKit.WEBHOOK_TOKEN),
            subscription = PaymentProperties.Subscription(enabled = true),
            capturesAtWindowProviders = setOf("scripted"),
            captureCloseGrace = grace,
        ),
    )

    private fun handler(kit: PaymentLedgerKit, router: PaymentProviderRouter = kit.router) = OrderExpireTaskHandler(kit.store, router, kit.convergence, kit.properties)

    @Test
    fun `the expiry runs at the deadline plus the grace and a payment finished in the grace pays the order`() {
        val kit = kit()
        val order = kit.createAuthenticated()
        assertEquals(order.checkoutExpiresAt.plus(grace), kit.tasks.all(PaymentTaskTypes.ORDER_EXPIRE).single().task.runAt)

        kit.advance(ttl)
        kit.gateway.settle("pay_1") // 마감 뒤 결제창이 끝나며 돈이 잡혔다
        assertFailsWith<PaymentTaskRetryException> { handler(kit).handle(PaymentTaskRun(PaymentTaskTypes.ORDER_EXPIRE, order.id, 1, 12)) }
        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status, "inside the grace it neither asks nor closes")
        assertEquals(0, kit.gateway.lookupCalls.size)

        kit.advance(grace)
        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.PAID, kit.order(order.id).status)
        assertEquals(1, kit.tasks.pending(PaymentTaskTypes.ORDER_FULFIL).size)
    }

    @Test
    fun `after the grace a window that is still in progress has no payment and closes instead of retrying forever`() {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.advance(ttl.plus(grace))

        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(order.id).status)
        assertEquals(State.DONE, kit.tasks.all(PaymentTaskTypes.ORDER_EXPIRE).single().state)
    }

    @Test
    fun `a capturing provider whose bean is missing is marked for a person and never expired`() {
        val kit = kit()
        val order = kit.create().order
        kit.advance(ttl.plus(grace))
        val router = PaymentProviderRouter(listOf(ScriptedGateway(providerId = "elsewhere")), kit.properties)

        assertFailsWith<PaymentTaskPermanentException> { handler(kit, router).handle(PaymentTaskRun(PaymentTaskTypes.ORDER_EXPIRE, order.id, 1, 12)) }

        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status)
        assertEquals(PaymentReviewReason.CONFIRM_UNRESOLVED, kit.order(order.id).reviewReason)
    }

    @Test
    fun `a capturing provider under another mode is marked for a person and never expired`() {
        val kit = kit()
        val order = kit.create().order
        kit.gateway.mode = PaymentMode.LIVE
        kit.advance(ttl.plus(grace))

        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status)
        assertEquals(PaymentReviewReason.CONFIRM_UNRESOLVED, kit.order(order.id).reviewReason)
        assertEquals(State.DEAD, kit.tasks.all(PaymentTaskTypes.ORDER_EXPIRE).single().state)
    }

    @Test
    fun `a dead expiry job marks a capturing pending order for a person`() {
        val kit = kit()
        val order = kit.create().order

        handler(kit).onDead(PaymentTaskRun(PaymentTaskTypes.ORDER_EXPIRE, order.id, 12, 12))

        assertEquals(PaymentReviewReason.CONFIRM_UNRESOLVED, kit.order(order.id).reviewReason)
    }

    @Test
    fun `leaving the window does not close the order - it asks once and pays when the provider took the money`() {
        val kit = kit()
        val open = kit.createAuthenticated(key = "k1", paymentKey = "pay_1")
        assertEquals(PaymentOrderStatus.PENDING, kit.orders.abandon("acc_1", open.id).status, "no payment yet - stays open for the expiry to close")

        kit.gateway.settle("pay_1")
        assertEquals(PaymentOrderStatus.PAID, kit.orders.abandon("acc_1", open.id).status)
    }

    @Test
    fun `a confirm on a closed order asks the provider by payment key and reopens it as paid`() {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.advance(ttl.plus(grace))
        kit.runTasks(expire) // 진행 중 → EXPIRED
        kit.gateway.settle("pay_1")

        val reopened = kit.orders.confirm("acc_1", order.id, "pay_1", order.amount)

        assertEquals(PaymentOrderStatus.PAID, reopened.status)
        assertEquals(0, kit.gateway.confirmCalls.size, "no money-moving call on a closed order")
        assertEquals(1, kit.store.listEvents(order.id).count { it.type == PaymentEventType.REOPENED_PAID })
    }

    @Test
    fun `a confirm on a closed order without a payment at the provider is still refused`() {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.advance(ttl.plus(grace))
        kit.runTasks(expire)

        assertFailsWith<PaymentOrderNotPayableException> { kit.orders.confirm("acc_1", order.id, "pay_1", order.amount) }
        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(order.id).status)
    }

    @Test
    fun `a confirm after the deadline but inside the grace takes the normal confirm path`() {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.advance(ttl.plusMinutes(5))

        assertEquals(PaymentOrderStatus.PAID, kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status)
    }

    @Test
    fun `a new order for the same item does not silently close a capturing order past its deadline`() {
        val kit = kit()
        val first = kit.createAuthenticated(key = "k1")
        kit.advance(ttl.plusMinutes(1))

        assertFailsWith<PaymentOpenOrderExistsException> { kit.create(key = "k2") }
        assertEquals(PaymentOrderStatus.PENDING, kit.order(first.id).status)
        assertNull(kit.order(first.id).reviewReason)
    }
}
