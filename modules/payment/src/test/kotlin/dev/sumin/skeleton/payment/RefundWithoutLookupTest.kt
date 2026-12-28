package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 조회가 없는 결제사(승인 · 결제창 · 환불만): [PaymentRefundGateway.refundsWithoutLookup] 을 밝힌 결제사만 서버 환불이 열린다.
 * 깨끗한 답(환불됨 · 확정 거절)만 끝으로 친다. 모르면 줄을 열어 둔 채 정산 작업이 `REFUND_MISMATCH` 를 찍고(경보) 멈춘다 — 자동으로 닫지 않는다.
 */
class RefundWithoutLookupTest {
    private val op = "op_1"

    private fun queries(kit: PaymentLedgerKit) = PaymentQueries(kit.store, kit.router, kit.writer, kit.properties)

    @Test
    fun `a provider that did not declare it still cannot refund from the server`() {
        val (kit, _, order) = paidWithoutLookup(declared = false)
        assertFailsWith<PaymentRefundUnsupportedException> { kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1")) }
        assertEquals(RefundBlock.UNSUPPORTED, queries(kit).refundBlockOf(kit.order(order.id)))
    }

    @Test
    fun `a clean answer settles the refund without any lookup`() {
        val (kit, inner, order) = paidWithoutLookup()
        assertNull(queries(kit).refundBlockOf(kit.order(order.id)))
        inner.scriptRefund(RefundScript.Approve)

        val outcome = kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1"), expectedRefundable = 3000)

        assertEquals(PaymentRefundStatus.SUCCEEDED, outcome.refund.status)
        assertEquals(1000, kit.order(order.id).refundedAmount)
        assertEquals(2000, inner.refundRequests.single().expectedRemaining)
        assertTrue(inner.lookupCalls.isEmpty())
    }

    @Test
    fun `a definitive refusal closes the line`() {
        val (kit, inner, order) = paidWithoutLookup()
        inner.scriptRefund(RefundScript.Decline())
        assertFailsWith<PaymentRefundDeclinedException> { kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1")) }
        assertEquals(PaymentRefundStatus.FAILED, kit.store.listRefunds(order.id).single().status)
    }

    @Test
    fun `an unknown answer is handed to a person - the line stays open, the order is flagged and alerted, nothing closes it`() {
        val (kit, inner, order) = paidWithoutLookup()
        inner.scriptRefund(RefundScript.TimeoutApplied)

        val outcome = kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1"))
        assertEquals(PaymentRefundStatus.PENDING, outcome.refund.status)

        kit.advance(Duration.ofHours(1))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))
        kit.advance(Duration.ofDays(3))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_RECONCILE))

        assertEquals(PaymentRefundStatus.PENDING, kit.store.findRefund(outcome.refund.id)!!.status)
        assertEquals(PaymentReviewReason.REFUND_MISMATCH, kit.order(order.id).reviewReason)
        assertTrue(kit.review.flagged.any { it == order.id to PaymentReviewReason.REFUND_MISMATCH })
        // 표시가 있는 동안 다음 환불은 보내지 않는다
        assertFailsWith<PaymentRefundNotAllowedException> { kit.refunds.refund(op, order.id, "OPERATOR", 500, IdempotencyKey("k-2")) }
        assertEquals(1, inner.refundCalls.size)
    }
}

/** 조회 능력이 없는 결제사 — 안쪽 [ScriptedGateway] 에 승인 · 결제창 · 환불만 맡긴다. */
internal class NoLookupGateway(
    val inner: ScriptedGateway,
    override val refundsWithoutLookup: Boolean = true,
) : PaymentConfirmGateway by inner, PaymentCheckoutGateway by inner, PaymentRefundGateway by inner {
    override val providerId: String get() = inner.providerId
    override val mode: PaymentMode get() = inner.mode
    override val supportedCurrencies: Set<String> get() = inner.supportedCurrencies
    override val supportedCountries: Set<String> get() = inner.supportedCountries
    override fun minimumAmount(currency: String): Long? = inner.minimumAmount(currency)
}

internal data class NoLookupSetup(val kit: PaymentLedgerKit, val inner: ScriptedGateway, val order: PaymentOrder)

/** 조회 없는 결제사(`nolookup`)로 결제까지 끝난 3,000원 주문(결제 키 `pay_n`). */
internal fun paidWithoutLookup(declared: Boolean = true): NoLookupSetup {
    val inner = ScriptedGateway(providerId = "nolookup")
    val kit = PaymentLedgerKit(extraGateways = listOf(NoLookupGateway(inner, refundsWithoutLookup = declared)))
    val created = kit.orders.create(CreateOrderCommand("acc_1", "cheer", "cheer-3000", IdempotencyKey("key-n"), 1, provider = "nolookup")).order
    inner.authenticate("pay_n", created.id, created.amount)
    val paid = kit.orders.confirm("acc_1", created.id, "pay_n", created.amount)
    check(paid.status == PaymentOrderStatus.PAID) { "the setup order is not paid: ${paid.status}" }
    return NoLookupSetup(kit, inner, paid)
}
