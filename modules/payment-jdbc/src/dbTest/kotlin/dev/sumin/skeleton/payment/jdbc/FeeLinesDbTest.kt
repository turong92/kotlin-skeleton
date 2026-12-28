package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.payment.PaymentFeeLine
import dev.sumin.skeleton.payment.PaymentFeeLineKind
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.time.Instant
import java.time.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 두 방언에서: 수수료 줄은 (결제사, 줄 키) 하나에 한 줄 — 다시 받으면 덮는다. 되돌린 수수료(음수) · 지급일 없음도 그대로 남는다. */
class FeeLinesDbTest {
    private val store = PaymentDb.newStore()
    private val at = Instant.parse("2026-12-28T00:00:00.123456Z")

    @BeforeTest
    fun clean(): Unit = PaymentDb.clean()

    /** 적힌 줄을 표에서 바로 읽는다 — 저장소에는 읽는 길이 없다(계단 · 대사는 SQL 로 모은다). */
    private fun find(provider: String, key: String): PaymentFeeLine? = PaymentDb.jdbc.query(
        "select provider, line_key, order_id, refund_id, kind, currency, amount, fee, withheld_tax, payout, payout_date, recorded_at " +
            "from payment_fee_lines where provider = :provider and line_key = :key",
        mapOf("provider" to provider, "key" to key),
    ) { rs, _ ->
        PaymentFeeLine(
            rs.getString("provider"), rs.getString("line_key"), rs.getString("order_id"), rs.getString("refund_id"),
            PaymentFeeLineKind.valueOf(rs.getString("kind")), rs.getString("currency").trim(), rs.getLong("amount"), rs.getLong("fee"),
            rs.getLong("withheld_tax"), rs.getLong("payout"), rs.getObject("payout_date", LocalDate::class.java), DbTestDatabase.dialect.readInstant(rs, "recorded_at")!!,
        )
    }.firstOrNull()

    private fun line(key: String, fee: Long = 99, payout: Long = 9_901, kind: PaymentFeeLineKind = PaymentFeeLineKind.PAYMENT) = PaymentFeeLine(
        provider = "toss",
        lineKey = key,
        orderId = "ord_" + "a".repeat(32),
        refundId = if (kind == PaymentFeeLineKind.REFUND) "rfd_" + "b".repeat(32) else null,
        kind = kind,
        currency = "KRW",
        amount = if (kind == PaymentFeeLineKind.REFUND) -1_000 else 10_000,
        fee = fee,
        withheldTax = 0,
        payout = payout,
        payoutDate = LocalDate.parse("2026-12-29"),
        recordedAt = at,
    )

    @Test
    fun `the same line twice is one row holding the latest numbers`() {
        store.inTransaction { tx -> tx.upsertFeeLine(line("pay_A")) }
        val again = line("pay_A", fee = 120, payout = 9_880).copy(recordedAt = at.plusSeconds(86_400))
        store.inTransaction { tx -> tx.upsertFeeLine(again) }

        assertEquals(again, find("toss", "pay_A"))
        assertEquals(1L, PaymentDb.count("select count(*) from payment_fee_lines"))
    }

    @Test
    fun `a returned fee keeps its minus sign and a missing payout date stays empty`() {
        val refund = line("tx_cancel_A", fee = -33, payout = -967, kind = PaymentFeeLineKind.REFUND).copy(payoutDate = null)
        store.inTransaction { tx -> tx.upsertFeeLine(refund) }

        assertEquals(refund, find("toss", "tx_cancel_A"))
    }

    @Test
    fun `keys differing only in case are two lines and an unknown key is nothing`() {
        store.inTransaction { tx ->
            tx.upsertFeeLine(line("pay_A"))
            tx.upsertFeeLine(line("pay_a", fee = 1))
        }

        assertEquals(99L, find("toss", "pay_A")?.fee)
        assertEquals(1L, find("toss", "pay_a")?.fee)
        assertNull(find("toss", "pay_none"))
        assertNull(find("kakaopay", "pay_A"))
    }
}
