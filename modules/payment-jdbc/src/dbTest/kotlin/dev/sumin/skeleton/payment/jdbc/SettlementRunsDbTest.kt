package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.payment.PaymentMode
import dev.sumin.skeleton.payment.PaymentOrderStatus
import dev.sumin.skeleton.payment.PaymentRefundStatus
import dev.sumin.skeleton.payment.testing.PaymentTestOrders
import java.time.Instant
import java.time.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 두 방언에서: 정산 대사가 읽는 장부 질의(결제 시각 · 환불 완료 시각 구간, 결제사 · 모드로 거름)와 날짜당 한 줄(두 번째 넣기는 0행 → false). */
class SettlementRunsDbTest {
    private val store = PaymentDb.newStore()
    private val from = Instant.parse("2026-12-26T15:00:00Z")
    private val until = Instant.parse("2026-12-27T15:00:00Z")

    @BeforeTest
    fun clean(): Unit = PaymentDb.clean()

    private fun paid(key: String, at: Instant, provider: String = "toss", mode: PaymentMode = PaymentMode.TEST) =
        PaymentTestOrders.order(id = "ord_" + key.padEnd(32, 'a'), dedupeKey = "dk_$key", provider = provider, mode = mode, providerPaymentId = "pay_$key")
            .let { it.copy(status = PaymentOrderStatus.PAID, paidAt = at, paidAmount = it.amount.amount) }
            .also { order -> store.inTransaction { tx -> tx.insertOrderIfAbsent(order) } }

    @Test
    fun `orders paid inside the window of the asked provider and mode only, refunds completed inside it of those orders only`(): Unit {
        val inside = paid("in", from)
        paid("before", from.minusMillis(1))
        paid("atend", until)
        paid("other", from.plusSeconds(60), provider = "kakaopay")
        val live = paid("live", from.plusSeconds(60), mode = PaymentMode.LIVE)
        val done = PaymentTestOrders.refund(id = "rfd_" + "d".repeat(32), orderId = inside.id, status = PaymentRefundStatus.SUCCEEDED)
            .copy(completedAt = from.plusSeconds(120), providerRefundId = "rf_1")
        val late = PaymentTestOrders.refund(id = "rfd_" + "l".repeat(32), orderId = live.id, status = PaymentRefundStatus.SUCCEEDED)
            .copy(completedAt = from.plusSeconds(120), providerRefundId = "rf_2")
        listOf(done, late).forEach { refund ->
            store.inTransaction { tx ->
                tx.lockOrder(refund.orderId)
                tx.insertRefundIfAbsent(refund)
            }
        }

        assertEquals(listOf(inside.id), store.listOrdersPaidBetween("toss", PaymentMode.TEST, from, until).map { it.id })
        assertEquals(listOf(done.id), store.listRefundsCompletedBetween("toss", PaymentMode.TEST, from, until).map { it.id })
        assertEquals(emptyList(), store.listRefundsCompletedBetween("toss", PaymentMode.TEST, until, until.plusSeconds(3600)).map { it.id })
    }

    @Test
    fun `one settlement run per provider and date - the second insert changes nothing and the result is written later`(): Unit {
        val date = LocalDate.of(2026, 12, 27)
        val created = Instant.parse("2026-12-29T00:00:00Z")

        assertEquals(true, store.inTransaction { tx -> tx.insertSettlementRunIfAbsent("toss", date, created) })
        assertEquals(false, store.inTransaction { tx -> tx.insertSettlementRunIfAbsent("toss", date, created.plusSeconds(5)) })
        assertEquals(true, store.inTransaction { tx -> tx.insertSettlementRunIfAbsent("toss", date.plusDays(1), created) })
        val fresh = store.findSettlementRun("toss", date)!!
        assertEquals(date, fresh.date)
        assertNull(fresh.mismatches)
        assertEquals(created, fresh.createdAt)

        store.inTransaction { tx -> tx.recordSettlementRun("toss", date, 2, created.plusSeconds(60)) }

        val checked = store.findSettlementRun("toss", date)!!
        assertEquals(2, checked.mismatches)
        assertEquals(created.plusSeconds(60), checked.checkedAt)
        assertNull(store.findSettlementRun("toss", date.minusDays(1)))
    }
}
