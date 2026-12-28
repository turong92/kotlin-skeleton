package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.payment.IdempotencyKey
import dev.sumin.skeleton.payment.PaymentLookupGateway
import dev.sumin.skeleton.payment.PaymentLookupQuery
import dev.sumin.skeleton.payment.PaymentMode
import dev.sumin.skeleton.payment.PaymentOrderStatus
import dev.sumin.skeleton.payment.PaymentProviderRouter
import dev.sumin.skeleton.payment.PaymentRefundAmountExceededException
import dev.sumin.skeleton.payment.PaymentRefundGateway
import dev.sumin.skeleton.payment.PaymentRefundInProgressException
import dev.sumin.skeleton.payment.PaymentRefundNotAllowedException
import dev.sumin.skeleton.payment.PaymentRefundOrigin
import dev.sumin.skeleton.payment.PaymentRefundStatus
import dev.sumin.skeleton.payment.PaymentRefunds
import dev.sumin.skeleton.payment.PaymentSnapshot
import dev.sumin.skeleton.payment.PaymentTaskRun
import dev.sumin.skeleton.payment.PaymentTaskTypes
import dev.sumin.skeleton.payment.testing.ScriptedGateway
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import java.time.Duration
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 환불을 진짜 저장소 · 진짜 락 위에서 경주시킨다(스펙 §3 의 12 · 13 · 18, §13.2): 교착 없이 끝나고(`race` 의 60초 제한이 막힘을 잡는다) 승자는 하나, 합은 결제액을 넘지 않는다.
 * 락 순서는 늘 주문 → 환불이라 모든 경주가 `lockOrder` 에서 줄을 선다.
 */
class RefundConcurrencyDbTest {
    private val op = "op_1"

    @BeforeTest
    fun clean() = PaymentDb.clean()

    @Test
    fun `two refunds racing over a closed line that turns out to have landed send nothing`() {
        val kit = JdbcLedgerKit()
        val order = kit.paid()
        kit.gateway.scriptRefund(RefundScript.TimeoutAppliedLater)
        val line = kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        kit.time.advance(Duration.ofMinutes(2))
        kit.refundReconcile.handle(PaymentTaskRun(PaymentTaskTypes.REFUND_RECONCILE, line.id, 1, 12))
        assertEquals(PaymentRefundStatus.FAILED, kit.store.findRefund(line.id)!!.status, "closed as not applied")
        kit.gateway.applyLate() // 닫았던 그 환불이 결제사에서 뒤늦게 이뤄졌다 - 운영자는 「환불 안 됨」을 보고 다시 누른다

        // 둘 다 환불 전 확인의 조회 앞에서 만난다 - 둘 다 닫힌 줄을 본 뒤에 맞추기가 그 줄을 되살린다
        val meet = CyclicBarrier(2)
        val gateway = MeetAtLookup(kit.gateway, meet)
        val refunds = PaymentRefunds(kit.store, kit.tasks, PaymentProviderRouter(listOf(gateway), kit.properties), kit.convergence, kit.applier, kit.writer, kit.properties)
        val results = race(2) { n -> refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("again-$n")) }

        assertTrue(results.all { it.exceptionOrNull() is PaymentRefundNotAllowedException }, results.toString())
        assertEquals(1, kit.gateway.refundCalls.size, "nothing more went to the provider")
        assertEquals(PaymentRefundStatus.SUCCEEDED, kit.store.findRefund(line.id)!!.status)
        assertEquals(1, kit.store.listRefunds(order.id).size, "the refused refunds leave no line")
        assertEquals(1000, kit.order(order.id).refundedAmount)
        assertEquals(1000, kit.gateway.payment("pay_1")!!.refundedTotal)
    }

    /** 조회만 [meet] 에서 기다렸다가 넘긴다 — 나머지는 [inner] 그대로. */
    private class MeetAtLookup(private val inner: ScriptedGateway, private val meet: CyclicBarrier) :
        PaymentLookupGateway by inner, PaymentRefundGateway by inner {
        override val providerId: String get() = inner.providerId
        override val supportedCurrencies: Set<String> get() = inner.supportedCurrencies
        override val supportedCountries: Set<String> get() = inner.supportedCountries
        override val mode: PaymentMode get() = inner.mode
        override fun minimumAmount(currency: String): Long? = inner.minimumAmount(currency)
        override fun lookup(query: PaymentLookupQuery): PaymentSnapshot? {
            meet.await(10, TimeUnit.SECONDS)
            return inner.lookup(query)
        }
    }


    @Test
    fun `sixteen syncs finding the same provider cancel leave one provider line and an apply that runs once`() {
        val kit = JdbcLedgerKit()
        val order = kit.paid()
        kit.gateway.consoleCancel("pay_1", 1000) // 결제사 관리 화면에서 한 번 취소했다 - 장부는 모른다

        val results = race(16) { kit.refunds.sync(op, order.id) }

        assertTrue(results.all { it.isSuccess }, results.mapNotNull { it.exceptionOrNull() }.toString())
        val lines = kit.store.listRefunds(order.id)
        assertEquals(1, lines.size)
        assertEquals(PaymentRefundOrigin.PROVIDER, lines.single().origin)
        assertEquals("txn_1", lines.single().providerRefundId)
        assertEquals(1000, kit.order(order.id).refundedAmount, "counted once")
        // 맞춘 뒤에도 회수가 안 끝난 줄은 맞추기마다 회수 작업을 한 번씩 다시 넣는다(최대 16개) - 작업이 쌓여도 회수는 한 번이다
        val applyJobs = PaymentDb.count("select count(*) from jobs where job_type = :t", "t" to PaymentTaskTypes.REFUND_APPLY)
        assertTrue(applyJobs in 1..16, "apply jobs: $applyJobs")
        val lineId = lines.single().id
        repeat(applyJobs.toInt() + 1) { kit.applier.tryApply(lineId) }
        assertEquals(1, kit.listener.refunded.size, "the app's refund hook ran once")
    }

    @Test
    fun `refunds racing with each other, an approval, a sync and the settle job end without deadlock and never exceed the paid amount`() {
        repeat(5) { round ->
            PaymentDb.clean()
            val kit = JdbcLedgerKit()
            val order = kit.paid(key = "key-$round", paymentKey = "pay_$round")
            val request = kit.refunds.request("acc_1", order.id, "DUPLICATE", 1000, IdempotencyKey("req-$round")).refund
            kit.gateway.scriptRefund(RefundScript.TimeoutApplied) // 하나는 모름으로 끝나 열린 채 남는다

            val results = race(8) { n ->
                when (n) {
                    0 -> kit.refunds.approve(op, request.id)
                    1 -> kit.refunds.sync(op, order.id)
                    2 -> kit.refundReconcile.handle(PaymentTaskRun(PaymentTaskTypes.REFUND_RECONCILE, request.id, 1, 12))
                    else -> kit.refunds.refund(op, order.id, "OPERATOR", 1000, IdempotencyKey("op-$round-$n"))
                }
            }

            val unexpected = results.mapNotNull { it.exceptionOrNull() }.filterNot {
                it is PaymentRefundInProgressException || it is PaymentRefundNotAllowedException || it is PaymentRefundAmountExceededException || it is dev.sumin.skeleton.payment.PaymentTaskRetryException
            }
            assertEquals(emptyList(), unexpected, "round $round")
            val final = kit.order(order.id)
            val succeeded = kit.store.listRefunds(order.id).filter { it.status == PaymentRefundStatus.SUCCEEDED }
            assertTrue(final.refundedAmount <= 3000, "round $round: ${final.refundedAmount}")
            assertEquals(succeeded.sumOf { it.amount.amount }, final.refundedAmount, "round $round: the order total is the sum of the succeeded lines")
            assertTrue(kit.store.listRefunds(order.id).count { it.openKey != null } <= 1, "round $round: one open slot")
            assertEquals(kit.gateway.payment("pay_$round")!!.refundedTotal, final.refundedAmount + openAmount(kit, order.id), "round $round: the provider's total is the ledger's plus what is still unknown")
        }
    }

    private fun openAmount(kit: JdbcLedgerKit, orderId: String): Long =
        kit.store.listRefunds(orderId).filter { it.status == PaymentRefundStatus.PENDING }.sumOf { it.amount.amount }
}
