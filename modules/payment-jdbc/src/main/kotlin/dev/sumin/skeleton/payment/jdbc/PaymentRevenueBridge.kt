package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.common.account.TestAccountFilter
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.common.dashboard.DashboardWaterfall
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallCurrency
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallPart
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallStep
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallStep.Kind
import dev.sumin.skeleton.payment.PaymentOrders
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/**
 * 매출 계단(워터폴): 할인 전 → 할인 → 결제 금액 → 환불 → **순매출(= [NetRevenueMetric] 타일, 같은 거르기 [CurrentModeOrders] + 시험 계정)** → 수수료 → 결제사가 낸 세금 → 정산받을 돈. 통화마다 따로.
 * 수수료 · 세금은 `payment_fee_lines` 의 결제사가 말한 값 그대로 — 결제 줄은 그 주문의 `paid_at` 기간, 환불 줄은 **이뤄진(`SUCCEEDED`)** 그 환불의 `completed_at` 기간에 든다.
 * 합계 막대는 겹으로 가른다: `settled`(수수료를 아는 몫 − 수수료 − 세금, 장부 금액 기준이라 결제사 금액이 달라도 다리가 닫힌다) · `pending`(수수료를 알려 주는 결제사([feeSources])인데 아직 줄이 없다) ·
 * `unreported.<결제사>`(수수료를 알려 주지 않는 결제사). 모르는 몫을 추정하지 않는다. 결제사 없는 쿠폰 무료 주문은 수수료 0 으로 안다.
 * 결제 줄이 없어도 그 주문이 **수수료 줄이 있는 이뤄진 환불로 전부 돌려졌으면** 안다(수수료 0) — 토스는 같은 날 결제 · 전액 취소를 취소 줄 하나로만 정산한다.
 */
class PaymentRevenueBridge(
    private val jdbc: NamedParameterJdbcTemplate,
    private val dialect: SqlDialect,
    private val orders: CurrentModeOrders,
    filter: TestAccountFilter = TestAccountFilter.NONE,
    private val feeSources: () -> Set<String>,
) : DashboardWaterfall {
    private val notTest = filter.notTestSql("o.account_id")
    override val key = "payment.revenue-bridge"
    override val label = "Revenue bridge"
    override val link = "/admin/payments"

    override fun steps(range: DashboardRange): DashboardResult<List<DashboardWaterfallCurrency>> {
        val (mode, modeParams) = orders.clause()
        val params = mapOf("from" to dialect.instantParam(range.from), "to" to dialect.instantParam(range.to)) + modeParams
        val sums = HashMap<String, Sums>()
        fun of(currency: String) = sums.getOrPut(currency.trim()) { Sums() }
        val paidWindow = "o.paid_at >= :from and o.paid_at < :to and o.paid_amount is not null and $mode and $notTest"
        val refundWindow = "r.status = 'SUCCEEDED' and r.completed_at >= :from and r.completed_at < :to and $mode and $notTest"

        jdbc.query(
            "select x.currency, x.provider, x.known, sum(x.paid_amount) as paid, sum(x.discount_amount) as discount from (" +
                "select o.currency, o.provider, o.paid_amount, o.discount_amount, case when $KNOWN_ORDER then 1 else 0 end as known " +
                "from payment_orders o where $paidWindow) x group by x.currency, x.provider, x.known",
            params,
        ) { rs ->
            val s = of(rs.getString("currency"))
            val paid = rs.getLong("paid")
            s.paid += paid
            s.discount += rs.getLong("discount")
            if (rs.getInt("known") == 1) s.known += paid else s.unknown.merge(rs.getString("provider"), paid, Long::plus)
        }
        jdbc.query(
            "select x.currency, x.provider, x.known, sum(x.amount) as refunded from (" +
                "select r.currency, o.provider, r.amount, case when o.provider = '$FREE' or $REFUND_HAS_LINE then 1 else 0 end as known " +
                "from payment_refunds r join payment_orders o on o.id = r.order_id where $refundWindow) x group by x.currency, x.provider, x.known",
            params,
        ) { rs ->
            val s = of(rs.getString("currency"))
            val refunded = rs.getLong("refunded")
            s.refunded += refunded
            if (rs.getInt("known") == 1) s.known -= refunded else s.unknown.merge(rs.getString("provider"), -refunded, Long::plus)
        }
        val fees = { rs: java.sql.ResultSet ->
            val s = of(rs.getString("currency"))
            s.fee += rs.getLong("fee")
            s.tax += rs.getLong("tax")
            s.lines += rs.getLong("n")
        }
        jdbc.query(
            "select o.currency as currency, sum(f.fee) as fee, sum(f.withheld_tax) as tax, count(*) as n from payment_fee_lines f join payment_orders o on o.id = f.order_id " +
                "where f.kind = 'PAYMENT' and f.currency = o.currency and $paidWindow group by o.currency",
            params,
            fees,
        )
        jdbc.query(
            "select r.currency as currency, sum(f.fee) as fee, sum(f.withheld_tax) as tax, count(*) as n from payment_fee_lines f join payment_refunds r on r.id = f.refund_id " +
                "join payment_orders o on o.id = r.order_id where f.kind = 'REFUND' and f.currency = r.currency and $refundWindow group by r.currency",
            params,
            fees,
        )
        val reporting = feeSources()
        return DashboardResult(DashboardResult.Status.OK, sums.toSortedMap().map { (currency, s) -> DashboardWaterfallCurrency(currency, s.steps(reporting)) })
    }

    private class Sums {
        var paid = 0L
        var discount = 0L
        var refunded = 0L
        var fee = 0L
        var tax = 0L
        var lines = 0L
        /** 수수료를 아는 주문 · 환불의 장부 금액(결제 − 환불) */
        var known = 0L
        /** 수수료를 모르는 몫, 결제사별(결제 − 환불) */
        val unknown = sortedMapOf<String, Long>()

        fun steps(reporting: Set<String>): List<DashboardWaterfallStep> {
            val net = paid - refunded
            val pending = unknown.filterKeys { it in reporting }.values.sum()
            val parts = listOf(DashboardWaterfallPart("settled", "Settled", known - fee - tax)) +
                listOfNotNull(pending.takeIf { it != 0L }?.let { DashboardWaterfallPart("pending", "Not settled yet", it) }) +
                unknown.filter { (provider, amount) -> provider !in reporting && amount != 0L }.map { (provider, amount) -> DashboardWaterfallPart("unreported.$provider", provider, amount) }
            return listOfNotNull(
                DashboardWaterfallStep("gross", "Before discounts", paid + discount, Kind.START),
                if (discount != 0L) DashboardWaterfallStep("discount", "Discounts", -discount, Kind.DELTA) else null,
                DashboardWaterfallStep("paid", "Paid", paid, Kind.SUBTOTAL),
                DashboardWaterfallStep("refunds", "Refunds", -refunded, Kind.DELTA),
                DashboardWaterfallStep("net", "Net revenue", net, Kind.SUBTOTAL),
                if (lines > 0) DashboardWaterfallStep("fees", "Fees", -fee, Kind.DELTA) else null,
                if (tax != 0L) DashboardWaterfallStep("tax", "Tax withheld by provider", -tax, Kind.DELTA) else null,
                DashboardWaterfallStep("payout", "To be paid out", net - fee - tax, Kind.TOTAL, parts),
            )
        }
    }

    private companion object {
        const val FREE = PaymentOrders.FREE_PROVIDER

        /** 이 환불에 결제사가 말한 환불 줄이 있다(통화가 같은 것만). 별칭 `r` */
        const val REFUND_HAS_LINE = "exists (select 1 from payment_fee_lines fr where fr.refund_id = r.id and fr.kind = 'REFUND' and fr.currency = r.currency)"

        /** 이 주문의 수수료를 안다: 쿠폰 무료 · 결제 줄이 있다 · 결제 줄 없이 환불 줄이 있는 이뤄진 환불로 전부 돌려졌다. 별칭 `o` */
        const val KNOWN_ORDER = "o.provider = '$FREE' " +
            "or exists (select 1 from payment_fee_lines fp where fp.order_id = o.id and fp.kind = 'PAYMENT' and fp.currency = o.currency) " +
            "or o.paid_amount <= (select coalesce(sum(r2.amount), 0) from payment_refunds r2 where r2.order_id = o.id and r2.status = 'SUCCEEDED' " +
            "and exists (select 1 from payment_fee_lines f2 where f2.refund_id = r2.id and f2.kind = 'REFUND' and f2.currency = r2.currency))"
    }
}
