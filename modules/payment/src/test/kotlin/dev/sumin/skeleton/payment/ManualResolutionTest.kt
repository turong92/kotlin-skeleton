package dev.sumin.skeleton.payment

import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.ConfirmScript
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 운영자 손 마감 — 조회가 없는 결제사에서 결제사가 끝내 답을 주지 못한 줄을, 운영자가 결제사 콘솔에서 본 결과로 닫는다.
 * **돈을 움직이지 않는다**(결제사를 부르지 않는다 — 장부에 적기만). 조회되는 결제사 · 이미 깨끗한 줄은 409(「결제사와 맞추기」가 답이다). 같은 줄을 두 번 닫으면 409, 같은 키의 기록은 그대로 돌려준다.
 */
class ManualResolutionTest {
    private val op = "op_1"

    /** 조회 없는 결제사의 승인이 끝내 답이 없어 `CONFIRMING` + `CONFIRM_UNRESOLVED` 로 남은 3,000원 주문. */
    private fun unresolvedOrder(): NoLookupSetup {
        val inner = dev.sumin.skeleton.payment.testing.ScriptedGateway(providerId = "nolookup")
        val kit = PaymentLedgerKit(extraGateways = listOf(NoLookupGateway(inner)))
        val created = kit.orders.create(CreateOrderCommand("acc_1", "cheer", "cheer-3000", IdempotencyKey("key-n"), 1, provider = "nolookup")).order
        inner.authenticate("pay_n", created.id, created.amount)
        inner.script(ConfirmScript.TimeoutNotApplied)
        kit.orders.confirm("acc_1", created.id, "pay_n", created.amount)
        kit.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.ORDER_RECONCILE))
        val order = kit.order(created.id)
        check(order.status == PaymentOrderStatus.CONFIRMING && order.reviewReason == PaymentReviewReason.CONFIRM_UNRESOLVED) { "setup: ${order.status} ${order.reviewReason}" }
        return NoLookupSetup(kit, inner, order)
    }

    /** 조회 없는 결제사의 환불이 시간 초과로 모름 — 정산 작업이 `REFUND_MISMATCH` 를 찍고 멈춘 1,000원 줄. */
    private fun unresolvedRefund(script: RefundScript = RefundScript.TimeoutApplied): Triple<NoLookupSetup, PaymentRefund, Int> {
        val setup = paidWithoutLookup()
        setup.inner.scriptRefund(script)
        val line = setup.kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        setup.kit.advance(Duration.ofHours(1))
        setup.kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        check(setup.kit.order(setup.order.id).reviewReason == PaymentReviewReason.REFUND_MISMATCH)
        return Triple(setup, line, setup.inner.refundCalls.size)
    }

    private fun actions(kit: PaymentLedgerKit) = kit.audit.actions.map { it.action to it.targetId }

    // --- 주문 ---

    @Test
    fun `resolve-paid records the payment the operator saw without calling the provider, once`() {
        val (kit, inner, order) = unresolvedOrder()
        val confirmCalls = inner.confirmCalls.size

        val paid = kit.manual.resolvePaid(op, order.id, paidAmount = 3000, providerPaymentId = null, confirmedAtProvider = true)

        assertEquals(PaymentOrderStatus.PAID, paid.status)
        assertEquals(3000, paid.paidAmount)
        assertNull(paid.reviewReason)
        assertEquals(confirmCalls, inner.confirmCalls.size)
        assertEquals(listOf("payment.order.resolved-paid" to order.id), actions(kit))
        // 두 번째는 닫을 것이 없다
        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.resolvePaid(op, order.id, 3000, null, confirmedAtProvider = true) }
        assertEquals(1, kit.audit.actions.size)
    }

    @Test
    fun `resolve-paid with an amount other than the ledger's is refused and changes nothing`() {
        val (kit, _, order) = unresolvedOrder()
        assertFailsWith<PaymentManualAmountMismatchException> { kit.manual.resolvePaid(op, order.id, 2000, null, confirmedAtProvider = true) }
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
        assertTrue(kit.audit.actions.isEmpty())
    }

    @Test
    fun `without the console confirmation nothing is resolved`() {
        val (kit, _, order) = unresolvedOrder()
        assertFailsWith<PaymentOrderCloseNeedsConfirmationException> { kit.manual.resolvePaid(op, order.id, 3000, null, confirmedAtProvider = false) }
        assertFailsWith<PaymentOrderCloseNeedsConfirmationException> { kit.manual.resolveUnpaid(op, order.id, confirmedAtProvider = false) }
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
    }

    @Test
    fun `resolve-unpaid closes the order as FAILED by the operator, once`() {
        val (kit, _, order) = unresolvedOrder()

        val failed = kit.manual.resolveUnpaid(op, order.id, confirmedAtProvider = true)

        assertEquals(PaymentOrderStatus.FAILED, failed.status)
        assertEquals("OPERATOR_CLOSED", failed.failureCode)
        assertEquals(listOf("payment.order.resolved-unpaid" to order.id), actions(kit))
        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.resolveUnpaid(op, order.id, confirmedAtProvider = true) }
    }

    @Test
    fun `a provider that can be asked is not resolved by hand - sync is the answer`() {
        val kit = PaymentLedgerKit()
        val created = kit.createAuthenticated("acc_1", paymentKey = "pay_u")
        kit.gateway.script(ConfirmScript.TimeoutNotApplied)
        kit.orders.confirm("acc_1", created.id, "pay_u", created.amount)
        kit.store.inTransaction { tx -> tx.updateOrder(tx.lockOrder(created.id)!!.copy(reviewReason = PaymentReviewReason.CONFIRM_UNRESOLVED)) }

        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.resolvePaid(op, created.id, 3000, null, confirmedAtProvider = true) }
        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.resolveUnpaid(op, created.id, confirmedAtProvider = true) }
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(created.id).status)
    }

    @Test
    fun `a provider that is switched off is not resolved by hand - turn it back on and sync`() {
        val (kit, _, order) = unresolvedOrder()
        // 같은 장부, 결제사 「nolookup」 이 빠진 조립 — 다시 켜고 맞추면 손으로 적은 줄 옆에 한 줄이 더 생긴다
        val off = PaymentManualResolutions(
            kit.store, kit.tasks, PaymentProviderRouter(listOf(kit.gateway), kit.properties), kit.convergence, kit.applier, kit.writer, kit.audit, kit.properties.refund.settleDelay,
        )

        assertFailsWith<PaymentOrderNotClosableException> { off.resolvePaid(op, order.id, 3000, null, confirmedAtProvider = true) }
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
    }

    @Test
    fun `a payment key that belongs to another order is refused, not a storage error`() {
        val (kit, inner, order) = unresolvedOrder()
        val other = kit.orders.create(CreateOrderCommand("acc_2", "cheer", "cheer-3000", IdempotencyKey("key-m"), 1, provider = "nolookup")).order
        inner.authenticate("pay_m", other.id, other.amount)
        kit.orders.confirm("acc_2", other.id, "pay_m", other.amount)
        check(kit.order(other.id).status == PaymentOrderStatus.PAID)
        // 장부에 결제 키가 없는 주문 — 운영자가 콘솔에서 옮겨 적다 다른 주문의 키를 넣었다
        kit.store.inTransaction { tx -> tx.updateOrder(tx.lockOrder(order.id)!!.copy(providerPaymentId = null)) }

        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.resolvePaid(op, order.id, 3000, providerPaymentId = "pay_m", confirmedAtProvider = true) }
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.order(order.id).status)
        assertTrue(kit.audit.actions.isEmpty())
    }

    // --- 환불 줄 ---

    @Test
    fun `resolving an unknown refund as succeeded counts it once, clears the flag and sends nothing`() {
        val (setup, line, calls) = unresolvedRefund()
        val kit = setup.kit

        val outcome = kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_console", confirmedAtProvider = true)

        assertEquals(PaymentRefundStatus.SUCCEEDED, outcome.refund.status)
        assertEquals("rf_console", outcome.refund.providerRefundId)
        assertEquals(1000, kit.order(setup.order.id).refundedAmount)
        assertNull(kit.order(setup.order.id).reviewReason)
        assertEquals(calls, setup.inner.refundCalls.size)
        assertEquals(listOf("payment.refund.resolved" to line.id), actions(kit))
        // 두 번째는 닫을 것이 없다 — 금액도 두 번 세지 않는다
        assertFailsWith<PaymentRefundNotAllowedException> { kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_console", confirmedAtProvider = true) }
        assertEquals(1000, kit.order(setup.order.id).refundedAmount)
    }

    @Test
    fun `resolving an unknown refund as not applied closes the line and the order can be refunded again`() {
        val (setup, line, _) = unresolvedRefund(RefundScript.TimeoutNotApplied)
        val kit = setup.kit

        val outcome = kit.manual.resolveRefund(op, line.id, succeeded = false, providerRefundId = null, confirmedAtProvider = true)

        assertEquals(PaymentRefundStatus.FAILED, outcome.refund.status)
        assertEquals("NOT_APPLIED", outcome.refund.failureCode)
        assertEquals(0, kit.order(setup.order.id).refundedAmount)
        assertNull(kit.order(setup.order.id).reviewReason)
        setup.inner.scriptRefund(RefundScript.Approve)
        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-2")).refund.status)
    }

    @Test
    fun `a refund resolved as succeeded needs the provider's number so the same console refund is not counted again`() {
        val (setup, line, _) = unresolvedRefund()
        val kit = setup.kit

        assertFailsWith<FieldValidationException> { kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = null, confirmedAtProvider = true) }
        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(line.id)!!.status)

        kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_console", confirmedAtProvider = true)
        // 같은 콘솔 환불을 나중에 또 적으려 하면 번호로 걸린다 — 두 번 세지 않는다
        assertFailsWith<PaymentRefundNotAllowedException> {
            kit.manual.recordProviderRefund(op, setup.order.id, "OPERATOR", 1000, "rf_console", IdempotencyKey("r-again"), confirmedAtProvider = true)
        }
        assertEquals(1000, kit.order(setup.order.id).refundedAmount)
    }

    @Test
    fun `a provider number already on another line of the order is refused when resolving`() {
        val setup = paidWithoutLookup()
        val kit = setup.kit
        kit.manual.recordProviderRefund(op, setup.order.id, "OPERATOR", 500, "rf_other", IdempotencyKey("r-1"), confirmedAtProvider = true)
        setup.inner.scriptRefund(RefundScript.TimeoutApplied)
        val line = kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        kit.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        check(kit.order(setup.order.id).reviewReason == PaymentReviewReason.REFUND_MISMATCH)

        assertFailsWith<PaymentRefundNotAllowedException> { kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_other", confirmedAtProvider = true) }
        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(line.id)!!.status)
        assertEquals(500, kit.order(setup.order.id).refundedAmount)
    }

    @Test
    fun `a REFUND_MISMATCH left without an open line is cleared by the operator and the order can be refunded again`() {
        val (setup, line, _) = unresolvedRefund(RefundScript.TimeoutNotApplied)
        val kit = setup.kit
        // 열린 줄이 있는 동안은 주문 단위로 풀지 않는다 — 줄을 먼저 닫는다
        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.clearRefundReview(op, setup.order.id, confirmedAtProvider = true) }
        // 표시가 찍힌 뒤 다른 길(웹훅 · 늦은 응답)이 줄을 닫았다 — 표시만 남아 다음 환불을 모두 막는다
        kit.store.inTransaction { tx ->
            tx.lockOrder(setup.order.id)
            tx.updateRefund(tx.lockRefund(line.id)!!.copy(status = PaymentRefundStatus.FAILED, failureCode = RefundSettlement.NOT_APPLIED, openKey = null, completedAt = kit.time.now()))
        }
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-2")) }

        assertFailsWith<PaymentOrderCloseNeedsConfirmationException> { kit.manual.clearRefundReview(op, setup.order.id, confirmedAtProvider = false) }
        kit.manual.clearRefundReview(op, setup.order.id, confirmedAtProvider = true)

        assertNull(kit.order(setup.order.id).reviewReason)
        assertEquals(listOf("payment.order.refund-review-cleared" to setup.order.id), actions(kit))
        setup.inner.scriptRefund(RefundScript.Approve)
        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-3")).refund.status)
        // 두 번째는 풀 것이 없다
        assertFailsWith<PaymentOrderNotClosableException> { kit.manual.clearRefundReview(op, setup.order.id, confirmedAtProvider = true) }
    }

    /** 결제사가 「접수」라고 답하고 접수 알림이 번호 `rf_n` 을 붙인 1,000원 줄 — `settle-delay` 가 지나 손으로 닫을 수 있다. */
    private fun numberedPendingRefund(): Pair<NoLookupSetup, PaymentRefund> {
        val setup = paidWithoutLookup()
        setup.inner.scriptRefund(RefundScript.AnswerPending)
        val line = setup.kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        push(setup, line, PushedRefundStatus.PENDING_APPROVAL)
        setup.kit.advance(Duration.ofHours(1))
        val numbered = setup.kit.store.findRefund(line.id)!!
        check(numbered.status == PaymentRefundStatus.PENDING && numbered.providerRefundId == "rf_n") { "setup: ${numbered.status} ${numbered.providerRefundId}" }
        return setup to numbered
    }

    private var pushSeq = 0

    /** 결제사가 번호 `rf_n` 의 환불 소식을 웹훅으로 밀어 준다(웹훅 처리 작업이 부르는 것과 같은 길). */
    private fun push(setup: NoLookupSetup, line: PaymentRefund, status: PushedRefundStatus) {
        val gateway = dev.sumin.skeleton.payment.testing.FakePushGateway(providerId = "nolookup", mode = setup.inner.mode)
        val event = PushedRefund("evt_${++pushSeq}", setup.kit.time.now(), PushedRefundKind.REFUND, "rf_n", "pay_n", status, line.amount)
        setup.kit.store.inTransaction { tx -> setup.kit.pushed.apply(tx, gateway, event) }
    }

    @Test
    fun `a line closed by hand as not applied that the provider then approves is reviewed by clearing the flag, and the next refund goes out`() {
        val (setup, line) = numberedPendingRefund()
        val kit = setup.kit
        kit.manual.resolveRefund(op, line.id, succeeded = false, providerRefundId = null, confirmedAtProvider = true)
        // 닫은 뒤 결제사가 접수한 환불을 마치고 승인을 알려 왔다 — 줄을 되살리고 못 본 성공 표시로 다음 환불을 막는다
        setup.inner.applyLate()
        push(setup, line, PushedRefundStatus.APPROVED)
        assertEquals(RefundSettlement.LANDED_UNSEEN, kit.store.findRefund(line.id)!!.failureCode)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(setup.order.id).reviewReason)
        kit.advance(Duration.ofMinutes(5))

        // 조회가 없어 sync 로는 표시를 못 지운다 — 운영자가 콘솔에서 보고 푼다
        kit.manual.clearRefundReview(op, setup.order.id, confirmedAtProvider = true)

        assertNull(kit.store.findRefund(line.id)!!.failureCode)
        assertNull(kit.order(setup.order.id).reviewReason)
        assertTrue(kit.store.listEvents(setup.order.id).any { it.providerCode == LedgerRefundConvergence.LANDING_REVIEWED })
        setup.inner.scriptRefund(RefundScript.Approve)
        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-2")).refund.status)
        assertEquals(2000, kit.order(setup.order.id).refundedAmount)
    }

    @Test
    fun `resolving a numbered line as succeeded keeps its number - another number is refused`() {
        val (setup, line) = numberedPendingRefund()
        val kit = setup.kit

        assertFailsWith<PaymentRefundNotAllowedException> { kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_console", confirmedAtProvider = true) }
        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(line.id)!!.status)

        kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_n", confirmedAtProvider = true)
        // 같은 번호의 승인 웹훅이 와도 짝을 찾아 두 번 세지 않는다
        push(setup, line, PushedRefundStatus.APPROVED)
        assertEquals(1000, kit.order(setup.order.id).refundedAmount)
        assertEquals(1, kit.store.listRefunds(setup.order.id).size)
    }

    @Test
    fun `a refund line that is not waiting for a person is not resolved by hand`() {
        val setup = paidWithoutLookup()
        setup.inner.scriptRefund(RefundScript.TimeoutApplied)
        val line = setup.kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        // 아직 정산 작업이 보지 않았다 — 표시가 없다
        assertFailsWith<PaymentRefundNotAllowedException> { setup.kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_console", confirmedAtProvider = true) }
        assertEquals(PaymentRefundStatus.PENDING, setup.kit.store.findRefund(line.id)!!.status)
    }

    @Test
    fun `a timed-out refund is resolved by hand and alerted even when another money reason holds the review box`() {
        val setup = paidWithoutLookup()
        val kit = setup.kit
        setup.inner.scriptRefund(RefundScript.TimeoutApplied)
        val line = kit.refunds.refund(op, setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        // 정산 작업이 보기 전에 다른 돈 이유가 칸을 쥐었다 — REFUND_MISMATCH 는 그 칸에 못 찍힌다
        kit.store.inTransaction { tx -> tx.updateOrder(tx.lockOrder(setup.order.id)!!.copy(reviewReason = PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED)) }
        kit.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))

        // 칸은 못 찍어도 사람에게는 알린다
        assertTrue(setup.order.id to PaymentReviewReason.REFUND_MISMATCH in kit.review.flagged)
        kit.manual.resolveRefund(op, line.id, succeeded = true, providerRefundId = "rf_console", confirmedAtProvider = true)

        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status)
        assertEquals(1000, kit.order(setup.order.id).refundedAmount)
        // 칸을 쥔 이유는 그 이유의 길로 푼다 — 손 마감이 건드리지 않는다
        assertEquals(PaymentReviewReason.SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED, kit.order(setup.order.id).reviewReason)
    }

    // --- 콘솔에서 한 환불 기록 ---

    @Test
    fun `a console refund is recorded as a PROVIDER line without calling the provider and the same key replays it`() {
        val (kit, inner, order) = paidWithoutLookup()

        val first = kit.manual.recordProviderRefund(op, order.id, "OPERATOR", 1000, "rf_c1", IdempotencyKey("r-1"), confirmedAtProvider = true)
        val again = kit.manual.recordProviderRefund(op, order.id, "OPERATOR", 1000, "rf_c1", IdempotencyKey("r-1"), confirmedAtProvider = true)

        assertEquals(PaymentRefundStatus.SUCCEEDED, first.refund.status)
        assertEquals(PaymentRefundOrigin.PROVIDER, first.refund.origin)
        assertEquals(first.refund.id, again.refund.id)
        assertTrue(again.replayed)
        assertEquals(1, kit.store.listRefunds(order.id).size)
        assertEquals(1000, kit.order(order.id).refundedAmount)
        assertTrue(inner.refundCalls.isEmpty())
        assertEquals(listOf("payment.refund.recorded" to first.refund.id), actions(kit))
        // 같은 취소 번호를 다른 키로 또 적지 않는다
        assertFailsWith<PaymentRefundNotAllowedException> { kit.manual.recordProviderRefund(op, order.id, "OPERATOR", 1000, "rf_c1", IdempotencyKey("r-2"), confirmedAtProvider = true) }
        assertEquals(1000, kit.order(order.id).refundedAmount)
    }

    @Test
    fun `a console refund larger than what the ledger has left is refused`() {
        val (kit, _, order) = paidWithoutLookup()
        assertFailsWith<PaymentManualAmountMismatchException> { kit.manual.recordProviderRefund(op, order.id, "OPERATOR", 3001, "rf_c1", IdempotencyKey("r-1"), confirmedAtProvider = true) }
        assertFailsWith<PaymentOrderCloseNeedsConfirmationException> { kit.manual.recordProviderRefund(op, order.id, "OPERATOR", 1000, "rf_c1", IdempotencyKey("r-1"), confirmedAtProvider = false) }
        assertTrue(kit.store.listRefunds(order.id).isEmpty())
    }

    @Test
    fun `a provider that can be asked does not take a hand-recorded refund`() {
        val kit = PaymentLedgerKit()
        val order = kit.paid()
        assertFailsWith<PaymentRefundNotAllowedException> { kit.manual.recordProviderRefund(op, order.id, "OPERATOR", 1000, "rf_c1", IdempotencyKey("r-1"), confirmedAtProvider = true) }
        assertTrue(kit.store.listRefunds(order.id).isEmpty())
    }
}
