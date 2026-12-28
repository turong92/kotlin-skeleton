package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.payment.PaymentEventType
import dev.sumin.skeleton.payment.PaymentOrder
import dev.sumin.skeleton.payment.PaymentOrderStatus
import dev.sumin.skeleton.payment.PaymentProperties
import dev.sumin.skeleton.payment.PaymentTaskRun
import dev.sumin.skeleton.payment.PaymentTaskTypes
import dev.sumin.skeleton.payment.testing.ScriptedGateway.ConfirmScript
import java.time.Duration
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 창 마감 결제사의 멈춘 `CONFIRMING` 만료 — 진짜 DB(두 방언)의 주문 줄 락 위에서 조회 작업과 웹훅이 다툰다.
 * 어느 쪽이 먼저 락을 잡아도 돈이 잡힌 주문은 `PAID` 로 모이고 지급은 한 번이다.
 */
class CaptureWindowExpiryDbTest {
    private val ttl = Duration.ofMinutes(30)
    private val grace = Duration.ofHours(1)

    @BeforeTest
    fun clean() = PaymentDb.clean()

    private fun kit() = JdbcLedgerKit(PaymentProperties(capturesAtWindowProviders = setOf("scripted"), captureCloseGrace = grace))

    private fun confirmingInProgress(kit: JdbcLedgerKit): PaymentOrder {
        val order = kit.createAuthenticated()
        kit.gateway.script(ConfirmScript.TimeoutNotApplied)
        check(kit.orders.confirm("acc_1", order.id, "pay_1", order.amount).status == PaymentOrderStatus.CONFIRMING)
        kit.time.advance(ttl.plus(grace))
        return order
    }

    private fun reconcile(kit: JdbcLedgerKit, order: PaymentOrder) = kit.reconcile.handle(PaymentTaskRun(PaymentTaskTypes.ORDER_RECONCILE, order.id, 1, 12))

    private fun webhook(kit: JdbcLedgerKit, order: PaymentOrder) {
        kit.gateway.settle("pay_1")
        kit.deliver(kit.gateway.webhookDelivery(orderId = order.id))
        val id = kit.store.listWebhookEvents(null, null, 1).single().id
        kit.webhook.handle(PaymentTaskRun(PaymentTaskTypes.WEBHOOK, id.toString(), 1, 5))
    }

    private fun fulfilJobs() = PaymentDb.count("select count(*) from jobs where job_type = :t", "t" to PaymentTaskTypes.ORDER_FULFIL)

    private fun events(kit: JdbcLedgerKit, order: PaymentOrder, type: PaymentEventType) = kit.store.listEvents(order.id).count { it.type == type }

    @Test
    fun `a paid webhook that takes the row between the reconcile lookup and its lock keeps the order paid`() {
        val kit = kit()
        val order = confirmingInProgress(kit)
        kit.gateway.afterLookup = { // 조회 작업은 「진행 중」을 읽었고, 락을 잡기 전에 결제가 끝나 웹훅이 먼저 맞춘다
            kit.gateway.afterLookup = null
            webhook(kit, order)
        }

        reconcile(kit, order)

        assertEquals(PaymentOrderStatus.PAID, kit.order(order.id).status)
        assertEquals(0, events(kit, order, PaymentEventType.EXPIRED), "the stale in-progress answer did not close a paid row")
        assertEquals(1, fulfilJobs(), "one fulfil job")
    }

    @Test
    fun `a paid webhook after the reconcile job closed the order reopens it once`() {
        val kit = kit()
        val order = confirmingInProgress(kit)

        reconcile(kit, order)
        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(order.id).status)
        webhook(kit, order)

        assertEquals(PaymentOrderStatus.PAID, kit.order(order.id).status)
        assertEquals(1, events(kit, order, PaymentEventType.REOPENED_PAID))
        assertEquals(1, fulfilJobs(), "one fulfil job")
    }
}
