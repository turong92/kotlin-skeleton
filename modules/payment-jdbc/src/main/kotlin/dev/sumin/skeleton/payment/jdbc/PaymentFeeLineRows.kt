package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.payment.PaymentFeeLine
import dev.sumin.skeleton.payment.PaymentFeeLineKind
import java.sql.ResultSet
import java.time.LocalDate
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource

/** 수수료 줄(`payment_fee_lines`) ↔ SQL. 같은 (provider, line_key) 는 덮는다 — 방언마다 upsert 문이 다르다. 시각은 [SqlDialect] 로만. */
internal class PaymentFeeLineRows(private val dialect: SqlDialect) {
    private val columns = listOf("provider", "line_key", "order_id", "refund_id", "kind", "currency", "amount", "fee", "withheld_tax", "payout", "payout_date", "recorded_at")
    private val updated = columns - listOf("provider", "line_key")

    val select: String = "select ${columns.joinToString()} from payment_fee_lines"

    val upsert: String = "insert into payment_fee_lines (${columns.joinToString()}) values (${columns.joinToString { ":$it" }}) " +
        if (dialect.vendor == "postgresql") {
            "on conflict (provider, line_key) do update set " + updated.joinToString { "$it = excluded.$it" }
        } else {
            "as new on duplicate key update " + updated.joinToString { "$it = new.$it" }
        }

    fun line(rs: ResultSet) = PaymentFeeLine(
        provider = rs.getString("provider"),
        lineKey = rs.getString("line_key"),
        orderId = rs.getString("order_id"),
        refundId = rs.getString("refund_id"),
        kind = PaymentFeeLineKind.valueOf(rs.getString("kind")),
        currency = rs.getString("currency").trim(),
        amount = rs.getLong("amount"),
        fee = rs.getLong("fee"),
        withheldTax = rs.getLong("withheld_tax"),
        payout = rs.getLong("payout"),
        payoutDate = rs.getObject("payout_date", LocalDate::class.java),
        recordedAt = dialect.readInstant(rs, "recorded_at")!!,
    )

    fun params(line: PaymentFeeLine): MapSqlParameterSource = MapSqlParameterSource()
        .addValue("provider", line.provider)
        .addValue("line_key", line.lineKey)
        .addValue("order_id", line.orderId)
        .addValue("refund_id", line.refundId)
        .addValue("kind", line.kind.name)
        .addValue("currency", line.currency)
        .addValue("amount", line.amount)
        .addValue("fee", line.fee)
        .addValue("withheld_tax", line.withheldTax)
        .addValue("payout", line.payout)
        .addValue("payout_date", line.payoutDate?.let(java.sql.Date::valueOf), java.sql.Types.DATE)
        .addValue("recorded_at", dialect.instantParam(line.recordedAt))
}
