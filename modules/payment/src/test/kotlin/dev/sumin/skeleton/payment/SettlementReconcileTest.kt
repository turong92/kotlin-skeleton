package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 정산 대사(돈): 네 가지 불일치 · 다 맞으면 경보 없음 · 꺼짐이면 작업 없음 · 실패 재시도 · 날짜마다 한 번. 장부는 고치지 않는다. */
class SettlementReconcileTest {
    private val zone = ZoneId.of("Asia/Seoul")

    /** T0 = 2026-10-08T00:00Z = 서울 10-08 09:00 — 그날 결제한 주문을 10-10 06:00(서울) 뒤에 맞춘다. */
    private val day = LocalDate.of(2026, 10, 8)

    private inner class Fixture(enabled: Boolean = true, maxAttempts: Int = 3) {
        val kit = PaymentLedgerKit(properties = PaymentProperties(settlementReconcile = PaymentProperties.SettlementReconcile(enabled = enabled, maxAttempts = maxAttempts, maxCalls = 4)))
        val source = FakeSettlementSource(kit.gateway.providerId, zone)
        val alert = RecordingSettlementAlert()
        val handler = SettlementReconcileTaskHandler(kit.store, kit.tasks, listOf(source), kit.writer, kit.properties, alert)
        private val runner = DefaultPaymentTaskRunner(listOf(handler))

        fun paidLine(order: PaymentOrder, amount: Long = order.amount.amount, currency: String = order.amount.currency) =
            SettlementTransaction(order.providerPaymentId!!, order.id, amount, currency, SettlementTransactionKind.PAYMENT, order.paidAt!!)

        /** 맞출 시각으로 옮겨 기동 때처럼 걸고 돈다. */
        fun reconcile() {
            kit.time.advance(Duration.between(kit.time.now(), SettlementReconcileTaskHandler.runAt(zone, day)).plusMinutes(1))
            handler.scheduleLatest()
            run()
        }

        fun run(): Int = kit.tasks.runDue(runner, kit.time.now(), setOf(PaymentTaskTypes.SETTLEMENT_RECONCILE))

        fun recorded(): Int? = kit.store.findSettlementRun(source.providerId, day)?.mismatches
    }

    @Test
    fun `every line matches - recorded as zero, no alert, and the next day is chained`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order)
        reconcile()
        assertEquals(0, recorded())
        assertTrue(alert.mismatched.isEmpty())
        assertEquals(listOf("scripted:${day.plusDays(1)}"), kit.tasks.pending(PaymentTaskTypes.SETTLEMENT_RECONCILE).map { it.task.subjectId })
    }

    @Test
    fun `a payment the provider settled but the ledger has not paid is one mismatch`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order)
        source.lines += SettlementTransaction("pay_unknown", "ord_unknown", 3000, "KRW", SettlementTransactionKind.PAYMENT, order.paidAt!!)
        reconcile()
        assertEquals(1, recorded())
        assertEquals(listOf("scripted:$day:1"), alert.mismatched)
    }

    @Test
    fun `a paid order the provider does not have is one mismatch`(): Unit = with(Fixture()) {
        kit.paid()
        reconcile()
        assertEquals(1, recorded())
        assertEquals(listOf("scripted:$day:1"), alert.mismatched)
    }

    @Test
    fun `a different amount and a different currency are one mismatch each, folded into one alert`(): Unit = with(Fixture()) {
        val first = kit.paid()
        val second = kit.paid(key = "key-2", paymentKey = "pay_2")
        source.lines += paidLine(first, amount = first.amount.amount - 1)
        source.lines += paidLine(second, currency = "USD")
        reconcile()
        assertEquals(2, recorded())
        assertEquals(listOf("scripted:$day:2"), alert.mismatched)
        assertEquals(PaymentOrderStatus.PAID, kit.order(first.id).status, "the ledger is not changed")
    }

    @Test
    fun `provider cancels that do not add up to the ledger's refunds are one mismatch`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", 1000, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        assertEquals(PaymentRefundStatus.SUCCEEDED, refund.status)
        source.lines += paidLine(order)
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, 400, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!)
        reconcile()
        assertEquals(1, recorded())
        assertEquals(listOf("scripted:$day:1"), alert.mismatched)
    }

    @Test
    fun `a payment paid and fully cancelled the same day shows only as a cancel line and is not missing at the provider`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", order.amount.amount, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, order.amount.amount, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!)
        reconcile()
        assertEquals(0, recorded())
        assertEquals(emptyList<String>(), alert.mismatched)
    }

    @Test
    fun `a lowercase currency from the catalog is the same currency`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order, currency = "krw")
        reconcile()
        assertEquals(0, recorded())
    }

    @Test
    fun `a line with our order id but another payment key is a mismatch even when the amount agrees`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order).copy(providerPaymentId = "pay_other")
        reconcile()
        assertEquals(1, recorded())
    }

    @Test
    fun `payment lines of one key are added up before they are compared`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order, amount = order.amount.amount - 1000)
        source.lines += paidLine(order, amount = 1000)
        reconcile()
        assertEquals(0, recorded())
    }

    @Test
    fun `switched off - no task is queued and nothing is read`(): Unit = with(Fixture(enabled = false)) {
        kit.paid()
        reconcile()
        assertTrue(kit.tasks.all(PaymentTaskTypes.SETTLEMENT_RECONCILE).isEmpty())
        assertNull(kit.store.findSettlementRun(source.providerId, day))
        assertEquals(0, source.calls)
    }

    @Test
    fun `two servers starting queue the day once`(): Unit = with(Fixture()) {
        kit.time.advance(Duration.ofDays(2))
        handler.scheduleLatest()
        handler.scheduleLatest()
        assertEquals(1, kit.tasks.all(PaymentTaskTypes.SETTLEMENT_RECONCILE).size)
    }

    @Test
    fun `a failed read is tried again and then reconciled`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order)
        source.failures = 2
        reconcile()
        run()
        run()
        assertEquals(0, recorded())
        assertEquals(3, source.calls)
        assertTrue(alert.failed.isEmpty())
    }

    @Test
    fun `reads that keep failing stop at the attempt cap with one failed alert`(): Unit = with(Fixture(maxAttempts = 2)) {
        source.failures = 10
        reconcile()
        repeat(4) { run() }
        assertEquals(2, source.calls)
        assertNull(recorded())
        assertEquals(listOf("scripted:$day"), alert.failed)
    }

    @Test
    fun `too many provider calls is not retried`(): Unit = with(Fixture()) {
        source.overLimit = true
        reconcile()
        repeat(3) { run() }
        assertEquals(1, source.calls)
        assertEquals(listOf("scripted:$day"), alert.failed)
    }
}

class FakeSettlementSource(override val providerId: String, override val zone: ZoneId) : PaymentSettlementSource {
    override val mode: PaymentMode = PaymentMode.TEST
    val lines = CopyOnWriteArrayList<SettlementTransaction>()
    var failures = 0
    var overLimit = false
    var calls = 0

    override fun transactions(from: LocalDate, to: LocalDate, maxCalls: Int): List<SettlementTransaction> {
        calls++
        if (overLimit) throw PaymentSettlementLimitException("more than $maxCalls pages")
        if (failures > 0) {
            failures--
            throw IllegalStateException("settlement read failed")
        }
        return lines.toList()
    }
}

class RecordingSettlementAlert : PaymentSettlementAlert {
    val mismatched = CopyOnWriteArrayList<String>()
    val failed = CopyOnWriteArrayList<String>()

    override fun mismatched(providerId: String, date: LocalDate, count: Int) {
        mismatched += "$providerId:$date:$count"
    }

    override fun failed(providerId: String, date: LocalDate) {
        failed += "$providerId:$date"
    }
}
