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

    // ---- 수수료 줄: 맞은 줄만, 결제사가 말한 값 그대로 ----

    @Test
    fun `a matched payment line writes one fee line with the provider's fee, payout and payout date`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order).copy(fee = 99, payout = order.amount.amount - 99, payoutDate = day.plusDays(3))
        reconcile()
        assertEquals(
            PaymentFeeLine(
                provider = source.providerId, lineKey = order.providerPaymentId!!, orderId = order.id, refundId = null, kind = PaymentFeeLineKind.PAYMENT,
                currency = "KRW", amount = order.amount.amount, fee = 99, withheldTax = 0, payout = order.amount.amount - 99, payoutDate = day.plusDays(3),
                recordedAt = kit.store.findSettlementRun(source.providerId, day)!!.checkedAt!!,
            ),
            kit.store.findFeeLine(source.providerId, order.providerPaymentId!!),
        )
    }

    @Test
    fun `payment lines of one key are one fee line with the fees and payouts added up`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order, amount = order.amount.amount - 1000).copy(fee = 50, payout = order.amount.amount - 1050)
        source.lines += paidLine(order, amount = 1000).copy(fee = 20, payout = 980)
        reconcile()
        val line = kit.store.findFeeLine(source.providerId, order.providerPaymentId!!)!!
        assertEquals(listOf(order.amount.amount, 70L, order.amount.amount - 70), listOf(line.amount, line.fee, line.payout))
    }

    @Test
    fun `the next day's reconcile reads the same line again and leaves one fee line`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order).copy(fee = 99, payout = order.amount.amount - 99)
        reconcile()
        kit.time.advance(Duration.ofDays(1))
        run()
        assertEquals(0, kit.store.findSettlementRun(source.providerId, day.plusDays(1))?.mismatches)
        assertEquals(listOf(order.providerPaymentId), kit.store.feeLines().map { it.lineKey })
    }

    @Test
    fun `a mismatched line writes no fee line while a matched line of the same day does`(): Unit = with(Fixture()) {
        val first = kit.paid()
        val second = kit.paid(key = "key-2", paymentKey = "pay_2")
        source.lines += paidLine(first, amount = first.amount.amount - 1).copy(fee = 10, payout = first.amount.amount - 11)
        source.lines += paidLine(second).copy(fee = 10, payout = second.amount.amount - 10)
        reconcile()
        assertEquals(1, recorded())
        assertEquals(listOf("pay_2"), kit.store.feeLines().map { it.lineKey })
    }

    @Test
    fun `a line without a fee writes nothing - the fee is not guessed`(): Unit = with(Fixture()) {
        val order = kit.paid()
        source.lines += paidLine(order)
        reconcile()
        assertEquals(0, recorded())
        assertTrue(kit.store.feeLines().isEmpty())
    }

    @Test
    fun `a matched cancel line writes a refund fee line keyed by the cancel's transaction key, with the fee sign as given`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", 1000, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        val transactionKey = checkNotNull(refund.providerRefundId)
        source.lines += paidLine(order).copy(fee = 99, payout = order.amount.amount - 99)
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, 1000, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = -33, payout = -967, transactionKey = transactionKey)
        reconcile()
        assertEquals(0, recorded())
        val line = kit.store.findFeeLine(source.providerId, transactionKey)!!
        assertEquals(PaymentFeeLineKind.REFUND, line.kind)
        assertEquals(listOf(order.id, refund.id), listOf(line.orderId, line.refundId))
        assertEquals(listOf(1000L, -33L, -967L), listOf(line.amount, line.fee, line.payout))
    }

    @Test
    fun `a payment paid and fully cancelled the same day with only cancel lines writes a zero-fee payment line next to the refund line`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", order.amount.amount, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        // 실제 경로: 토스 취소 줄은 amount · payOutAmount 가 음수, 수수료 0 이면 payout = −결제 금액
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, order.amount.amount, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = 0, payout = -order.amount.amount, transactionKey = refund.providerRefundId)
        reconcile()
        assertEquals(0, recorded())
        val line = kit.store.findFeeLine(source.providerId, order.providerPaymentId!!)!!
        assertEquals(listOf(PaymentFeeLineKind.PAYMENT, order.id, null), listOf(line.kind, line.orderId, line.refundId))
        assertEquals(listOf(order.amount.amount, 0L, 0L, order.amount.amount), listOf(line.amount, line.fee, line.withheldTax, line.payout))
        assertEquals(PaymentFeeLineKind.REFUND, kit.store.findFeeLine(source.providerId, refund.providerRefundId!!)!!.kind)
    }

    @Test
    fun `a same-day full cancel whose cancel line hands a fee back writes the payment line that fee came from`(): Unit = with(Fixture()) {
        // 취소 줄에 되돌린 수수료(−33)가 실리면 결제 수수료는 33 이었다 — 결제 줄 fee = −Σ 되돌린 수수료, payout = 결제 금액 − fee.
        // 그래야 계단의 정산받을 돈이 0(967 − 967)이고 「정산 전」에 결제 금액이 영구히 남지 않는다.
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", order.amount.amount, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, order.amount.amount, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = -33, payout = -(order.amount.amount - 33), transactionKey = refund.providerRefundId)
        reconcile()
        val payment = kit.store.findFeeLine(source.providerId, order.providerPaymentId!!)!!
        assertEquals(PaymentFeeLineKind.PAYMENT, payment.kind)
        assertEquals(order.amount.amount, payment.amount)
        assertEquals(33L, payment.fee)
        assertEquals(order.amount.amount - 33, payment.payout)
        assertEquals(0L, kit.store.feeLines().sumOf { it.payout }, "payment and cancel payouts cancel out")
    }

    @Test
    fun `a same-day full cancel whose cancel line charges a fee writes no payment line - a negative payment fee is not invented`(): Unit = with(Fixture()) {
        // 취소 줄 수수료가 양수(취소에 더 낸 수수료)면 결제 수수료가 음수가 되어 받을 돈이 0 으로 보인다(실제 −30) — 결제 줄은 「모름」
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", order.amount.amount, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, order.amount.amount, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = 30, payout = -30, transactionKey = refund.providerRefundId)
        reconcile()
        assertEquals(null, kit.store.findFeeLine(source.providerId, order.providerPaymentId!!))
        assertEquals(listOf(PaymentFeeLineKind.REFUND), kit.store.feeLines().map { it.kind })
    }

    @Test
    fun `a same-day full cancel whose cancel fee is unknown writes no payment line either`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", order.amount.amount, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, order.amount.amount, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = null, payout = 0, transactionKey = refund.providerRefundId)
        reconcile()
        assertEquals(0, recorded())
        assertTrue(kit.store.feeLines().isEmpty())
    }

    @Test
    fun `a partial same-day cancel with no payment line writes no payment line - the payment fee stays unknown`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", 1000, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, 1000, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = -30, payout = -970, transactionKey = refund.providerRefundId)
        reconcile()
        assertEquals(listOf(refund.providerRefundId), kit.store.feeLines().map { it.lineKey })
    }

    @Test
    fun `cancels that do not add up write no refund fee line`(): Unit = with(Fixture()) {
        val order = kit.paid()
        kit.refunds.refund("op_1", order.id, "OPERATOR", 1000, IdempotencyKey("r-1"))
        kit.runTasks(setOf(PaymentTaskTypes.REFUND_APPLY))
        val refund = kit.store.listRefunds(order.id).single()
        source.lines += paidLine(order).copy(fee = 99, payout = order.amount.amount - 99)
        source.lines += SettlementTransaction(order.providerPaymentId!!, order.id, 400, "KRW", SettlementTransactionKind.CANCEL, refund.completedAt!!, fee = -10, payout = -390, transactionKey = refund.providerRefundId)
        reconcile()
        assertEquals(1, recorded())
        assertEquals(listOf(order.providerPaymentId), kit.store.feeLines().map { it.lineKey })
    }

    @Test
    fun `switched off - no fee line is written`(): Unit = with(Fixture(enabled = false)) {
        val order = kit.paid()
        source.lines += paidLine(order).copy(fee = 99, payout = order.amount.amount - 99)
        reconcile()
        assertTrue(kit.store.feeLines().isEmpty())
    }

    @Test
    fun `fee sources are the settlement sources that report fees, and only while the reconcile is on`() {
        val reporting = object : PaymentSettlementSource by FakeSettlementSource("toss", zone) {
            override val reportsFees = true
        }
        val silent = FakeSettlementSource("other", zone)
        fun of(enabled: Boolean) = PaymentFeeSources.of(listOf(reporting, silent), PaymentProperties(settlementReconcile = PaymentProperties.SettlementReconcile(enabled = enabled))).providerIds
        assertEquals(setOf("toss"), of(enabled = true))
        assertEquals(emptySet(), of(enabled = false))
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
