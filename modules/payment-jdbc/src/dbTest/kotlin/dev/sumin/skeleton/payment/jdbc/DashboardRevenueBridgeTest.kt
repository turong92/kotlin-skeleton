package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.common.account.TestAccountFilter
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallPart
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallStep
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallStep.Kind
import dev.sumin.skeleton.payment.SettlementTransaction
import dev.sumin.skeleton.payment.SettlementTransactionKind
import dev.sumin.skeleton.payment.settledFeeLines
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource

/**
 * 돈 회귀: 매출 계단. 모든 경우에 순매출 막대 = 순매출 타일([NetRevenueMetric]), 합계 막대 = 순매출 − 수수료 − 세금 = 겹의 합.
 * 수수료를 모르는 몫은 추정하지 않고 「수수료 아직 모름」(수수료를 알려 주는 결제사) · 「결제사」(알려 주지 않는 결제사) 겹으로 남는다. 두 방언에서 같다.
 */
class DashboardRevenueBridgeTest {
    private val week1 = range("2026-10-12T00:00:00Z", "2026-10-19T00:00:00Z")
    private val week2 = range("2026-10-19T00:00:00Z", "2026-10-26T00:00:00Z")
    private val orders = CurrentModeOrders { listOf("toss" to "TEST", "paddle" to "TEST", "naverpay" to "TEST") }
    private val leaveTestOut = TestAccountFilter { column -> "$column <> 'acc_test'" }
    private val feeSources = setOf("toss", "paddle")   // 네이버페이는 수수료를 알려 주지 않는다

    @BeforeTest
    fun clean() = PaymentDb.clean()

    private fun range(from: String, to: String) = DashboardRange(Instant.parse(from), Instant.parse(to), ZoneOffset.UTC)
    private fun ts(at: String) = DbTestDatabase.dialect.instantParam(Instant.parse(at))

    private fun paid(id: String, amount: Long, at: String, provider: String = "toss", currency: String = "KRW", mode: String = "TEST", account: String = "acc_1", discount: Long = 0) {
        PaymentDb.jdbc.update(
            """insert into payment_orders (id, account_id, kind, status, provider, provider_mode, currency, amount, paid_amount, discount_amount, item_type, item_ref, order_name,
                                           origin_type, checkout_expires_at, paid_at, created_at, updated_at)
               values (:id, :account, 'ONE_TIME', 'PAID', :provider, :mode, :currency, :amount, :amount, :discount, 'cheer', 'c', 'Cheer', 'CHECKOUT', :now, :paidAt, :now, :now)""",
            MapSqlParameterSource().addValue("id", id).addValue("account", account).addValue("provider", provider).addValue("mode", mode).addValue("currency", currency)
                .addValue("amount", amount).addValue("discount", discount).addValue("paidAt", ts(at)).addValue("now", ts("2026-10-01T00:00:00Z")),
        )
    }

    private fun refund(order: String, amount: Long, completedAt: String?, status: String = "SUCCEEDED", currency: String = "KRW"): String {
        val id = PaymentDb.unique("rfd")
        PaymentDb.jdbc.update(
            """insert into payment_refunds (id, order_id, status, origin, amount, currency, reason_code, requested_at, completed_at, created_at, updated_at)
               values (:id, :order, :status, 'USER', :amount, :currency, 'CUSTOMER_REQUEST', :now, :completedAt, :now, :now)""",
            MapSqlParameterSource().addValue("id", id).addValue("order", order).addValue("status", status).addValue("amount", amount).addValue("currency", currency)
                .addValue("completedAt", completedAt?.let(::ts)).addValue("now", ts("2026-10-01T00:00:00Z")),
        )
        return id
    }

    /** 결제 줄 — 지급액 = 금액 − 수수료 − 세금. */
    private fun paymentLine(order: String, amount: Long, fee: Long, tax: Long = 0, provider: String = "toss", currency: String = "KRW") =
        line(provider, "pk_$order", order, null, "PAYMENT", currency, amount, fee, tax, amount - fee - tax)

    /** 환불 줄 — 결제사 부호 그대로: 금액 양수, 되돌린 수수료 · 세금 · 지급액 음수. */
    private fun refundLine(order: String, refund: String, amount: Long, fee: Long, tax: Long = 0, provider: String = "toss", currency: String = "KRW") =
        line(provider, "tx_$refund", order, refund, "REFUND", currency, amount, fee, tax, -amount - fee - tax)

    private fun line(provider: String, key: String, order: String, refund: String?, kind: String, currency: String, amount: Long, fee: Long, tax: Long, payout: Long) {
        PaymentDb.jdbc.update(
            """insert into payment_fee_lines (provider, line_key, order_id, refund_id, kind, currency, amount, fee, withheld_tax, payout, payout_date, recorded_at)
               values (:provider, :key, :order, :refund, :kind, :currency, :amount, :fee, :tax, :payout, null, :now)""",
            MapSqlParameterSource().addValue("provider", provider).addValue("key", key).addValue("order", order).addValue("refund", refund).addValue("kind", kind)
                .addValue("currency", currency).addValue("amount", amount).addValue("fee", fee).addValue("tax", tax).addValue("payout", payout).addValue("now", ts("2026-10-01T00:00:00Z")),
        )
    }

    private fun bridge(filter: TestAccountFilter = TestAccountFilter.NONE) = PaymentRevenueBridge(PaymentDb.jdbc, DbTestDatabase.dialect, orders, filter) { feeSources }

    /** 통화마다 계단 — 고정 규칙을 함께 확인한다: 순매출 막대 = 타일, 합계 = 순매출 + 수수료 · 세금 단계 = 겹의 합, 할인 전 + 할인 = 결제 금액. */
    private fun steps(range: DashboardRange, filter: TestAccountFilter = TestAccountFilter.NONE): Map<String, List<DashboardWaterfallStep>> {
        val result = bridge(filter).steps(range).data!!.associate { it.currency to it.steps }
        val tile = NetRevenueMetric(PaymentDb.jdbc, DbTestDatabase.dialect, orders, filter).value(range).data!!
        assertEquals(tile.associate { it.currency!! to it.amount }, result.mapValues { (_, s) -> s.amount("net") }, "net bar = net revenue tile")
        result.forEach { (currency, s) ->
            val total = s.single { it.kind == Kind.TOTAL }
            assertEquals(s.amount("net") + s.amountOrZero("fees") + s.amountOrZero("tax"), total.amount, "$currency: total = net − fees − tax")
            assertEquals(total.amount, total.parts!!.sumOf { it.amount }, "$currency: parts add up to the total")
            assertEquals(s.amount("paid"), s.amount("gross") + s.amountOrZero("discount"), "$currency: gross − discount = paid")
            assertEquals(s.amount("net"), s.amount("paid") + s.amount("refunds"), "$currency: paid − refunds = net")
        }
        return result
    }

    private fun List<DashboardWaterfallStep>.amount(key: String) = single { it.key == key }.amount
    private fun List<DashboardWaterfallStep>.amountOrZero(key: String) = firstOrNull { it.key == key }?.amount ?: 0L
    private fun List<DashboardWaterfallStep>.parts() = single { it.key == "payout" }.parts!!.associate { it.key to it.amount }

    @Test
    fun `every order has its fee line - settled is the providers' payouts minus refunds, nothing unknown, a returned fee comes back`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        paid("ord_2", 5000, "2026-10-14T01:00:00Z")
        paymentLine("ord_1", 10000, fee = 330)
        paymentLine("ord_2", 5000, fee = 165)
        val r = refund("ord_1", 1000, "2026-10-15T01:00:00Z")
        refundLine("ord_1", r, 1000, fee = -33)   // 되돌린 수수료

        val krw = steps(week1).getValue("KRW")

        assertEquals(listOf("gross", "paid", "refunds", "net", "fees", "payout"), krw.map { it.key }, "no discount, no tax: those steps are not drawn")
        assertEquals(listOf(Kind.START, Kind.SUBTOTAL, Kind.DELTA, Kind.SUBTOTAL, Kind.DELTA, Kind.TOTAL), krw.map { it.kind })
        assertEquals(-(330L + 165 - 33), krw.amount("fees"))
        val payouts = (10000L - 330) + (5000L - 165) + (-1000L + 33)
        assertEquals(mapOf("settled" to payouts), krw.parts(), "settled = sum of the fee lines' payouts, no unknown part")
    }

    @Test
    fun `no fee line at all - no fee step and everything is unknown`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        refund("ord_1", 2000, "2026-10-15T01:00:00Z")

        val krw = steps(week1).getValue("KRW")

        assertEquals(listOf("gross", "paid", "refunds", "net", "payout"), krw.map { it.key })
        assertEquals(mapOf("settled" to 0L, "pending" to 8000L), krw.parts())
    }

    @Test
    fun `a provider that gives no fees is its own unknown part, a not yet settled order is pending, a coupon-free order is settled with no fee`() {
        paid("ord_toss", 10000, "2026-10-13T01:00:00Z")                         // 수수료를 알려 주는데 아직 줄이 없다
        paid("ord_naver", 7000, "2026-10-13T02:00:00Z", provider = "naverpay")  // 수수료를 알려 주지 않는다
        paid("ord_free", 0, "2026-10-13T03:00:00Z", provider = "free", discount = 3000)
        paid("ord_done", 4000, "2026-10-13T04:00:00Z")
        paymentLine("ord_done", 4000, fee = 120)

        val krw = steps(week1).getValue("KRW")

        assertEquals(mapOf("settled" to 4000L - 120, "pending" to 10000L, "unreported.naverpay" to 7000L), krw.parts())
        assertEquals(-3000L, krw.amount("discount"))
        assertEquals(24000L, krw.amount("gross"))
        assertEquals("naverpay", krw.single { it.key == "payout" }.parts!!.single { it.key == "unreported.naverpay" }.label)
    }

    @Test
    fun `a refund this period of an order paid last period - the refund and its line's fee count in this period`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        paymentLine("ord_1", 10000, fee = 330)
        val r = refund("ord_1", 10000, "2026-10-20T01:00:00Z")
        refundLine("ord_1", r, 10000, fee = -330)

        val before = steps(week1).getValue("KRW")
        val now = steps(week2).getValue("KRW")

        assertEquals(-330L, before.amount("fees"))
        assertEquals(0L, now.amount("paid"))
        assertEquals(-10000L, now.amount("refunds"))
        assertEquals(330L, now.amount("fees"), "a returned fee raises the bar")
        assertEquals(mapOf("settled" to -10000L + 330), now.parts())
    }

    @Test
    fun `a same-day full cancel is known through the zero payment line the reconcile writes - a payment line is never guessed`() {
        // 토스: 같은 날 결제 · 전액 취소는 정산에 취소 줄만 온다 — 대사가 그 주문에 수수료 0 결제 줄을 적는다
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        val r = refund("ord_1", 10000, "2026-10-13T02:00:00Z")
        paymentLine("ord_1", 10000, fee = 0)
        refundLine("ord_1", r, 10000, fee = 0)
        // 부분 취소만 있고 결제 줄이 없는 주문은 수수료를 아직 모른다
        paid("ord_2", 5000, "2026-10-13T03:00:00Z")
        val r2 = refund("ord_2", 1000, "2026-10-13T04:00:00Z")
        refundLine("ord_2", r2, 1000, fee = -30)
        // 전액 환불됐어도 결제 줄이 없으면 결제 수수료를 모른다 — 환불 줄만 보고 「앎」으로 짐작하지 않는다
        paid("ord_3", 2000, "2026-10-13T05:00:00Z")
        val r3 = refund("ord_3", 2000, "2026-10-18T05:00:00Z")
        refundLine("ord_3", r3, 2000, fee = -60)

        val krw = steps(week1).getValue("KRW")

        assertEquals(mapOf("settled" to (0L - 1000 + 30 - 2000 + 60), "pending" to 7000L), krw.parts())
    }

    @Test
    fun `a same-day full cancel whose cancel line hands a fee back - the reconcile's lines settle to zero, nothing stays pending`() {
        // 토스: 1000원 같은 날 전액 취소, 취소 줄 amount 1000 · 되돌린 수수료 −33 · payOutAmount −967 — 대사가 적는 줄 그대로 계단에 넣는다
        paid("ord_1", 1000, "2026-10-13T01:00:00Z")
        val r = refund("ord_1", 1000, "2026-10-13T02:00:00Z")
        PaymentDb.jdbc.update("update payment_orders set provider_payment_id = 'pk_1' where id = 'ord_1'", MapSqlParameterSource())
        PaymentDb.jdbc.update("update payment_refunds set provider_refund_id = 'tx_1' where id = :id", MapSqlParameterSource("id", r))
        val store = PaymentDb.newStore()
        val cancel = SettlementTransaction("pk_1", "ord_1", 1000, "KRW", SettlementTransactionKind.CANCEL, Instant.parse("2026-10-13T02:00:00Z"), fee = -33, payout = -967, transactionKey = "tx_1")
        val lines = settledFeeLines(
            "toss", Instant.parse("2026-10-13T00:00:00Z"), Instant.parse("2026-10-14T00:00:00Z"), listOf(cancel),
            listOf(store.findOrder("ord_1")!!), store.listRefunds("ord_1"), emptyList(), Instant.parse("2026-10-14T01:00:00Z"),
        )
        store.inTransaction { tx -> lines.forEach(tx::upsertFeeLine) }

        val krw = steps(week1).getValue("KRW")

        assertEquals(0L, krw.amount("net"))
        assertEquals(0L, krw.amountOrZero("fees"), "the payment fee and the returned fee cancel out")
        assertEquals(mapOf("settled" to 0L), krw.parts(), "nothing to be paid out, nothing pending")
    }

    @Test
    fun `paddle withholds tax - a tax step, settled is the earnings`() {
        paid("ord_1", 1100, "2026-10-13T01:00:00Z", provider = "paddle", currency = "USD")
        paymentLine("ord_1", 1100, fee = 105, tax = 100, provider = "paddle", currency = "USD")

        val usd = steps(week1).getValue("USD")

        assertEquals(listOf("gross", "paid", "refunds", "net", "fees", "tax", "payout"), usd.map { it.key })
        assertEquals(-100L, usd.amount("tax"))
        assertEquals(mapOf("settled" to 1100L - 105 - 100), usd.parts())
    }

    @Test
    fun `failed pending rejected withdrawn and reversed refunds are not subtracted and their fee lines are ignored`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        paymentLine("ord_1", 10000, fee = 330)
        for (status in listOf("FAILED", "REJECTED", "WITHDRAWN", "REVERSED")) {
            val r = refund("ord_1", 1000, "2026-10-14T01:00:00Z", status = status)
            refundLine("ord_1", r, 1000, fee = -33)   // 차지백이 되돌려진 뒤에도 남는 환불 수수료 줄
        }
        refund("ord_1", 1000, null, status = "PENDING")

        val krw = steps(week1).getValue("KRW")

        assertEquals(0L, krw.amount("refunds"))
        assertEquals(-330L, krw.amount("fees"))
        assertEquals(mapOf("settled" to 10000L - 330), krw.parts())
    }

    @Test
    fun `test accounts, exempt orders and other modes are left out with their fee lines`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        paymentLine("ord_1", 10000, fee = 330)
        paid("ord_t", 7000, "2026-10-13T02:00:00Z", account = "acc_test")
        paymentLine("ord_t", 7000, fee = 210)
        paid("ord_live", 5000, "2026-10-13T03:00:00Z", mode = "LIVE")
        paymentLine("ord_live", 5000, fee = 150)
        paid("ord_exempt", 0, "2026-10-13T04:00:00Z", provider = "exempt", mode = "LIVE")

        val krw = steps(week1, leaveTestOut).getValue("KRW")

        assertEquals(10000L, krw.amount("paid"))
        assertEquals(-330L, krw.amount("fees"))
        assertEquals(mapOf("settled" to 10000L - 330), krw.parts())
    }

    @Test
    fun `a fee line whose amount disagrees with the ledger still closes the bridge`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        paymentLine("ord_1", 9000, fee = 300)   // 결제사가 말한 금액이 장부와 다르다

        val krw = steps(week1).getValue("KRW")

        assertEquals(-300L, krw.amount("fees"))
        assertEquals(mapOf("settled" to 10000L - 300), krw.parts(), "the ledger amount minus the fee, so the bars always add up")
    }

    @Test
    fun `two currencies are separate bridges`() {
        paid("ord_1", 10000, "2026-10-13T01:00:00Z")
        paymentLine("ord_1", 10000, fee = 330)
        paid("ord_2", 990, "2026-10-13T02:00:00Z", provider = "paddle", currency = "USD")

        val all = steps(week1)

        assertEquals(setOf("KRW", "USD"), all.keys)
        assertEquals(mapOf("settled" to 10000L - 330), all.getValue("KRW").parts())
        assertEquals(mapOf("settled" to 0L, "pending" to 990L), all.getValue("USD").parts())
        assertEquals(DashboardWaterfallPart("settled", "Settled", 9670), all.getValue("KRW").single { it.key == "payout" }.parts!!.single())
    }

    @Test
    fun `an empty period has no currency`() {
        assertEquals(emptyMap(), steps(week1))
    }
}
