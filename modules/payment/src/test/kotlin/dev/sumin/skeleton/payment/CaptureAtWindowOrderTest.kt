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

    // --- 표시된 `PENDING` 의 출구(리뷰 1) ---

    /** 모드를 바꾼 뒤 남은 창 마감 `PENDING` - 물을 수 없어 `CONFIRM_UNRESOLVED` 표시를 달고 굳는다. */
    private fun stuckAfterModeChange(kit: PaymentLedgerKit): PaymentOrder {
        val order = kit.createAuthenticated()
        kit.gateway.mode = PaymentMode.LIVE
        kit.advance(ttl.plus(grace))
        kit.runTasks(expire)
        check(kit.order(order.id).reviewReason == PaymentReviewReason.CONFIRM_UNRESOLVED)
        return order
    }

    @Test
    fun `a stuck capturing pending order closed by hand as unpaid frees the item to be bought again`() {
        val kit = kit()
        val order = stuckAfterModeChange(kit)

        val closed = kit.manual.resolveUnpaid("op_1", order.id, confirmedAtProvider = true)

        assertEquals(PaymentOrderStatus.EXPIRED, closed.status)
        assertNull(closed.reviewReason)
        assertEquals(PaymentOrderStatus.PENDING, kit.create(key = "k2").order.status, "the same item can be bought again")
    }

    @Test
    fun `a stuck capturing pending order closed by hand as paid is paid and fulfilled`() {
        val kit = kit()
        val order = stuckAfterModeChange(kit)

        assertEquals(PaymentOrderStatus.PAID, kit.manual.resolvePaid("op_1", order.id, 3000, "pay_1", confirmedAtProvider = true).status)
        assertEquals(1, kit.tasks.pending(PaymentTaskTypes.ORDER_FULFIL).size)
    }

    @Test
    fun `sync closes a marked capturing pending order when the provider has no payment`() {
        val kit = kit()
        val order = kit.create().order
        kit.advance(ttl.plus(grace))
        handler(kit).onDead(PaymentTaskRun(PaymentTaskTypes.ORDER_EXPIRE, order.id, 12, 12))

        val synced = kit.refunds.sync("op_1", order.id)

        assertEquals(PaymentOrderStatus.EXPIRED, synced.status)
        assertNull(synced.reviewReason)
    }

    @Test
    fun `sync does not close a marked keyless pending order of a provider that cannot answer by order id`() {
        val kit = kit()
        kit.gateway.orderLookupAnswers = false
        val order = kit.createAuthenticated()
        kit.advance(ttl.plus(grace))
        handler(kit).onDead(PaymentTaskRun(PaymentTaskTypes.ORDER_EXPIRE, order.id, 12, 12))

        assertFailsWith<PaymentProviderPaymentNotFoundException> { kit.refunds.sync("op_1", order.id) }
        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status, "an empty answer by order id is not 'no payment' here")
        assertEquals(PaymentReviewReason.CONFIRM_UNRESOLVED, kit.order(order.id).reviewReason)
    }

    @Test
    fun `a marked capturing pending order inside the grace is not closed by hand as unpaid`() {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.advance(ttl.plusMinutes(1))
        handler(kit).onDead(PaymentTaskRun(PaymentTaskTypes.ORDER_EXPIRE, order.id, 12, 12))

        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.resolveUnpaid("op_1", order.id, confirmedAtProvider = true) }
        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status)
    }

    // --- 늦은 승인 재오픈의 막이(리뷰 2 · 3 · 7) ---

    @Test
    fun `a late confirm on a provider without the lookup capability is refused without a mark nobody could clear`() {
        val kit = kit()
        val closed = expiredAuthenticated(kit)
        val confirmOnly = object : PaymentConfirmGateway {
            override val providerId = "scripted"
            override val mode = closed.providerMode
            override fun confirm(request: PaymentConfirmRequest) = kit.gateway.confirm(request)
        }

        assertFailsWith<PaymentOrderNotPayableException> {
            CaptureAtWindowOrders(kit.store, PaymentProviderRouter(listOf(confirmOnly), kit.properties), kit.convergence).reopenIfPaid(closed, "pay_1", closed.amount)
        }
        assertNull(kit.order(closed.id).reviewReason)
    }

    private fun expiredAuthenticated(kit: PaymentLedgerKit, paymentKey: String = "pay_1"): PaymentOrder {
        val order = kit.createAuthenticated(paymentKey = paymentKey)
        kit.advance(ttl.plus(grace))
        kit.runTasks(expire)
        check(kit.order(order.id).status == PaymentOrderStatus.EXPIRED)
        return order
    }

    @Test
    fun `a late confirm carrying another order's payment key is refused and leaves the closed order untouched`() {
        val kit = kit()
        val closed = expiredAuthenticated(kit, paymentKey = "pay_a")
        val other = kit.paid(key = "k2", paymentKey = "pay_b")
        check(other.status == PaymentOrderStatus.PAID)

        assertFailsWith<PaymentOrderNotPayableException> { kit.orders.confirm("acc_1", closed.id, "pay_b", closed.amount) }
        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(closed.id).status)
        assertNull(kit.order(closed.id).reviewReason, "no review mark or alert a user can raise at will")
    }

    @Test
    fun `a late confirm with a payment key the provider cannot take is refused before asking`() {
        val kit = kit()
        val closed = expiredAuthenticated(kit)
        kit.gateway.acceptsPaymentKey = { false }
        val asked = kit.gateway.lookupCalls.size

        assertFailsWith<dev.sumin.skeleton.common.FieldValidationException> { kit.orders.confirm("acc_1", closed.id, "pay_1", closed.amount) }
        assertEquals(asked, kit.gateway.lookupCalls.size)
        assertNull(kit.order(closed.id).reviewReason)
    }

    @Test
    fun `a late confirm whose lookup fails marks the closed order and answers unavailable, not the closed order`() {
        val kit = kit()
        val closed = expiredAuthenticated(kit)
        kit.gateway.failLookups(1)

        assertFailsWith<PaymentUnavailableException> { kit.orders.confirm("acc_1", closed.id, "pay_1", closed.amount) }
        assertEquals(PaymentReviewReason.CONFIRM_UNRESOLVED, kit.order(closed.id).reviewReason)

        // 그 표시의 출구 - 결제사가 결제가 아직 없다고 답하면 맞추기가 표시를 푼다(닫힌 줄은 그대로)
        val synced = kit.refunds.sync("op_1", closed.id)
        assertEquals(PaymentOrderStatus.EXPIRED, synced.status)
        assertNull(synced.reviewReason)
    }

    @Test
    fun `a racing late confirm with a different payment key on an already reopened order is refused`() {
        val kit = kit()
        val stale = expiredAuthenticated(kit)
        kit.gateway.settle("pay_1")
        kit.orders.confirm("acc_1", stale.id, "pay_1", stale.amount) // 먼저 온 요청이 다시 열었다
        kit.gateway.authenticate("pay_2", stale.id, stale.amount)
        kit.gateway.settle("pay_2")

        assertFailsWith<PaymentOrderNotPayableException> {
            CaptureAtWindowOrders(kit.store, kit.router, kit.convergence).reopenIfPaid(stale, "pay_2", stale.amount)
        }
    }

    @Test
    fun `a late confirm while the provider bean is missing marks the closed order and answers unavailable`() {
        val kit = kit()
        val closed = expiredAuthenticated(kit)
        val router = PaymentProviderRouter(listOf(ScriptedGateway(providerId = "elsewhere")), kit.properties)

        assertFailsWith<PaymentUnavailableException> {
            CaptureAtWindowOrders(kit.store, router, kit.convergence).reopenIfPaid(closed, "pay_1", closed.amount)
        }
        assertEquals(PaymentReviewReason.CONFIRM_UNRESOLVED, kit.order(closed.id).reviewReason)
    }

    @Test
    fun `a late confirm under another mode is still refused without a mark`() {
        val kit = kit()
        val closed = expiredAuthenticated(kit)
        kit.gateway.mode = PaymentMode.LIVE

        assertFailsWith<PaymentOrderNotPayableException> { kit.orders.confirm("acc_1", closed.id, "pay_1", closed.amount) }
        assertNull(kit.order(closed.id).reviewReason)
    }

    // --- 결제창을 그만두고 승인만 부른 `CONFIRMING`(조회가 「진행 중」) ---

    private val reconcile = setOf(PaymentTaskTypes.ORDER_RECONCILE)

    /** 결제창은 열렸지만 결제가 끝나지 않은 채 승인이 불렸다 - 승인 응답이 모름이라 `CONFIRMING`, 결제사 쪽 결제는 진행 중. */
    private fun confirmingInProgress(kit: PaymentLedgerKit): PaymentOrder {
        val order = kit.createAuthenticated()
        kit.gateway.script(ScriptedGateway.ConfirmScript.TimeoutNotApplied)
        check(kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status == PaymentOrderStatus.CONFIRMING)
        return order
    }

    @Test
    fun `a confirming order whose window is still in progress after the deadline and grace expires without a review mark`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.advance(ttl.plus(grace))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(order.id).status)
        assertNull(kit.order(order.id).reviewReason, "no CONFIRM_UNRESOLVED alert a user can raise per order")
        assertEquals(State.DONE, kit.tasks.all(PaymentTaskTypes.ORDER_RECONCILE).single().state)
    }

    @Test
    fun `a confirming capturing order in progress before the deadline and grace stays confirming`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.advance(ttl.plusMinutes(5))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
        assertNull(kit.order(order.id).reviewReason)
        assertEquals(State.PENDING, kit.tasks.all(PaymentTaskTypes.ORDER_RECONCILE).single().state, "it keeps asking")
    }

    @Test
    fun `a confirming capturing order the provider has no payment for is not closed`(): Unit {
        val kit = kit()
        val order = kit.create().order // 결제창 인증 없음 - 결제사는 그 결제를 모른다(null)
        kit.gateway.script(ScriptedGateway.ConfirmScript.ServerError)
        check(kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status == PaymentOrderStatus.CONFIRMING)
        kit.advance(ttl.plus(grace))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status, "an empty answer may hide another attempt that was paid")
    }

    @Test
    fun `a confirming order in progress of a provider that does not capture at the window stays confirming`(): Unit {
        val kit = PaymentLedgerKit()
        val order = kit.createAuthenticated()
        kit.gateway.script(ScriptedGateway.ConfirmScript.TimeoutNotApplied)
        check(kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status == PaymentOrderStatus.CONFIRMING)
        kit.advance(ttl.plus(grace))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
    }

    @Test
    fun `a late confirm on a stuck confirming order closed after the grace reopens it as paid`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.advance(ttl.plus(grace))
        kit.runTasks(reconcile)
        check(kit.order(order.id).status == PaymentOrderStatus.EXPIRED)
        kit.gateway.settle("pay_1")

        assertEquals(PaymentOrderStatus.PAID, kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status)
        assertEquals(1, kit.store.listEvents(order.id).count { it.type == PaymentEventType.REOPENED_PAID })
    }

    @Test
    fun `a late webhook on a stuck confirming order closed after the grace reopens it as paid`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.advance(ttl.plus(grace))
        kit.runTasks(reconcile)
        check(kit.order(order.id).status == PaymentOrderStatus.EXPIRED)
        kit.gateway.settle("pay_1")

        kit.deliver(kit.gateway.webhookDelivery(orderId = order.id))
        kit.runWebhooks()

        assertEquals(PaymentOrderStatus.PAID, kit.order(order.id).status)
        assertEquals(1, kit.store.listEvents(order.id).count { it.type == PaymentEventType.REOPENED_PAID })
    }

    @Test
    fun `a stuck confirming order the provider flagged as received is not closed after the grace`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.store.inTransaction { tx ->
            kit.convergence.flagReview(tx, checkNotNull(tx.lockOrder(order.id)), PaymentReviewReason.AMOUNT_MISMATCH, ConvergeContext(kit.gateway.mode, ConvergeSource.WEBHOOK))
        }
        kit.advance(ttl.plus(grace))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
        assertEquals(PaymentReviewReason.AMOUNT_MISMATCH, kit.order(order.id).reviewReason)
    }

    @Test
    fun `a confirm started inside the grace waits a full grace from the confirm before closing`(): Unit {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.advance(ttl.plus(grace).minusSeconds(30)) // 마감 + 유예 직전에 사용자가 결제창을 끝내고 돌아왔다
        kit.gateway.script(ScriptedGateway.ConfirmScript.TimeoutNotApplied)
        check(kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status == PaymentOrderStatus.CONFIRMING)
        kit.advance(Duration.ofMinutes(2))

        kit.runTasks(reconcile)
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status, "the provider may still be capturing the money")

        kit.advance(grace)
        kit.runTasks(reconcile)
        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(order.id).status)
    }

    @Test
    fun `an in-progress answer for another order's payment key does not close the order`(): Unit {
        val kit = kit()
        val order = kit.create().order
        kit.gateway.authenticate("pay_other", "order-of-someone-else", order.amount) // 전 주문 창의 결제 키를 다시 썼다
        kit.gateway.script(ScriptedGateway.ConfirmScript.TimeoutNotApplied)
        check(kit.orders.confirm("acc_1", order.id, "pay_other", order.amount).status == PaymentOrderStatus.CONFIRMING)
        kit.advance(ttl.plus(grace))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status, "this order's own payment was never asked about")
    }

    @Test
    fun `a stuck confirming subscription charge is not closed by the window rule`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.store.inTransaction { tx ->
            kit.writer.touch(tx, checkNotNull(tx.lockOrder(order.id)), PaymentEventType.CONVERGED, PaymentActor.SYSTEM) { it.copy(originType = PaymentOriginType.SUBSCRIPTION) }
        }
        kit.advance(ttl.plus(grace))

        kit.runTasks(reconcile)

        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
    }

    @Test
    fun `an operator sync closes a flagged confirming order whose window is still in progress after the grace`(): Unit {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.store.inTransaction { tx ->
            kit.convergence.flagReview(tx, checkNotNull(tx.lockOrder(order.id)), PaymentReviewReason.CONFIRM_UNRESOLVED, ConvergeContext(kit.gateway.mode, ConvergeSource.RECONCILE))
        }
        kit.advance(ttl.plus(grace))

        val synced = kit.refunds.sync("op_1", order.id)

        assertEquals(PaymentOrderStatus.EXPIRED, synced.status)
        assertNull(synced.reviewReason)
    }

    @Test
    fun `an approval answered after the order was closed in the meantime reopens it as paid`(): Unit {
        val kit = kit()
        val order = kit.createAuthenticated()
        kit.gateway.duringConfirm = { // 승인 응답이 오기 전에 조회 작업이 마감 + 유예 뒤 「진행 중」을 보고 닫았다
            kit.gateway.duringConfirm = null
            kit.advance(ttl.plus(grace).plusMinutes(1))
            kit.runTasks(reconcile)
            check(kit.order(order.id).status == PaymentOrderStatus.EXPIRED)
        }

        val confirmed = kit.orders.confirm("acc_1", order.id, "pay_1", order.amount)

        assertEquals(PaymentOrderStatus.PAID, confirmed.status)
        assertEquals(1, kit.store.listEvents(order.id).count { it.type == PaymentEventType.REOPENED_PAID })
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
