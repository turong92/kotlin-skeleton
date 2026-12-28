package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.FakePushGateway
import dev.sumin.skeleton.payment.testing.InMemoryPaymentTasks.State
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/** 푸시형 결제사(웹훅이 사실, 거래 번호로만 조회) 주문의 만료 작업 — 마감이 지났다고 조회 없이 닫지 않는다. */
class PushOrderExpiryTest {
    private val expire = setOf(PaymentTaskTypes.ORDER_EXPIRE)

    private fun paddleOrder(kit: PaymentLedgerKit): PaymentOrder =
        kit.orders.create(CreateOrderCommand("acc_1", "cheer", "cheer-3000", IdempotencyKey("tab-a"), provider = "paddle")).order

    @Test
    fun `a push order paid just before the deadline whose webhook is late is paid by the expiry task, not expired`() {
        val push = FakePushGateway()
        val kit = PaymentLedgerKit(push = push)
        val order = paddleOrder(kit)
        val txn = checkNotNull(kit.order(order.id).providerPaymentId)
        push.completeTransaction(txn, order.amount) // 결제는 끝났고 웹훅은 아직 안 왔다
        kit.advance(Duration.ofMinutes(31))

        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.PAID, kit.order(order.id).status)
        assertEquals(txn, push.lookupCalls.single().providerPaymentId, "asked once, by the transaction number")
    }

    @Test
    fun `an abandoned checkout whose transaction is still open at the provider is canceled there once and then expires`() {
        val push = FakePushGateway()
        val kit = PaymentLedgerKit(push = push)
        val order = paddleOrder(kit)
        val txn = checkNotNull(kit.order(order.id).providerPaymentId)
        kit.advance(Duration.ofMinutes(31))

        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(order.id).status)
        assertEquals(listOf(txn), push.transactionCancelCalls, "the open transaction is canceled once, so the abandoned checkout can no longer be paid")
    }

    @Test
    fun `an abandoned checkout whose cancel fails stays open and is retried`() {
        val push = FakePushGateway().apply { transactionCancelFails = true }
        val kit = PaymentLedgerKit(push = push)
        val order = paddleOrder(kit)
        kit.advance(Duration.ofMinutes(31))

        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status, "a checkout that may still be paid is not closed")
        assertEquals(State.PENDING, kit.tasks.all(PaymentTaskTypes.ORDER_EXPIRE).single().state, "the task stays for another try")
    }

    @Test
    fun `before the deadline the expiry task neither asks nor cancels`() {
        val push = FakePushGateway()
        val kit = PaymentLedgerKit(push = push)
        val order = paddleOrder(kit)

        // 작업이 마감 전에 불려도(큐가 이르게 깨운다) 결제 중인 결제창의 거래를 취소하면 안 된다
        kit.tasks.runDue(kit.runner, kit.time.now().plus(Duration.ofHours(1)), expire)

        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status)
        assertEquals(0, push.lookupCalls.size, "an open checkout is not asked about before its deadline")
        assertEquals(0, push.transactionCancelCalls.size)
    }

    @Test
    fun `a push order is left open and retried when the provider cannot be asked`() {
        val push = object : FakePushGateway() {
            override fun lookup(query: PaymentLookupQuery): PaymentSnapshot? = throw IllegalStateException("planted lookup failure")
        }
        val kit = PaymentLedgerKit(push = push)
        val order = paddleOrder(kit)
        kit.advance(Duration.ofMinutes(31))

        kit.runTasks(expire)

        assertEquals(PaymentOrderStatus.PENDING, kit.order(order.id).status)
        assertEquals(State.PENDING, kit.tasks.all(PaymentTaskTypes.ORDER_EXPIRE).single().state, "the task stays for another try")
    }
}
