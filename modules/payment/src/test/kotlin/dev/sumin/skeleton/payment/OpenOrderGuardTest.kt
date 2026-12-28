package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.ScriptedGateway.ConfirmScript
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 같은 계정 · 같은 품목 · 같은 수량의 **열린 주문**(`PENDING` · `CONFIRMING`)은 하나다 - 키가 다른 연타와 확인 중 재결제가 두 번째 청구가 되지 않게.
 * 끝난 주문(만료 · 실패 · 그만둠 · 결제됨)은 막지 않는다.
 */
class OpenOrderGuardTest {
    /** 가격을 시험이 바꾸는 카탈로그 - 같은 품목인데 금액이 달라진 경우. */
    private class PricedCatalog(var price: Long = 3000) : PaymentCatalog {
        override fun quote(request: PurchaseRequest): PurchaseQuote = PurchaseQuote(PaymentAmount(price, "KRW"), "Cheer")
    }

    @Test
    fun `two creates with different keys for the same item give one open order and the second gets it back`() {
        val kit = PaymentLedgerKit()

        val first = kit.create(key = "tap-1")
        val second = kit.create(key = "tap-2")

        assertEquals(first.order.id, second.order.id)
        assertTrue(second.replayed)
        assertNotNull(second.checkout)
        assertEquals(1, kit.store.allOrders().size)
    }

    @Test
    fun `an open order for the same item at another amount is a conflict and no second order is made`() {
        val catalog = PricedCatalog()
        val kit = PaymentLedgerKit(catalog = catalog)
        val first = kit.create(key = "tap-1")

        catalog.price = 5000
        val e = assertFailsWith<PaymentOpenOrderExistsException> { kit.create(key = "tap-2") }

        assertEquals(PaymentErrorCode.OPEN_ORDER_EXISTS, e.errorCode)
        assertEquals(first.order.id, e.orderId)
        assertEquals(1, kit.store.allOrders().size)
    }

    @Test
    fun `a new order while the same item is being confirmed is refused with the confirming code`() {
        val kit = PaymentLedgerKit()
        val created = kit.createAuthenticated(key = "tap-1")
        kit.gateway.script(ConfirmScript.TimeoutNotApplied)
        assertEquals(PaymentOrderStatus.CONFIRMING, kit.orders.confirm("acc_1", created.id, "pay_1", created.amount).status)

        val e = assertFailsWith<PaymentOrderConfirmingException> { kit.create(key = "tap-2") }

        assertEquals(PaymentErrorCode.ORDER_CONFIRMING, e.errorCode)
        assertEquals(created.id, e.orderId)
        assertEquals(1, kit.store.allOrders().size)
    }

    @Test
    fun `an open order past its checkout deadline does not block - it is closed and a new order is made`() {
        val kit = PaymentLedgerKit()
        val first = kit.create(key = "tap-1")
        kit.advance(Duration.ofMinutes(31))

        val second = kit.create(key = "tap-2")

        assertNotEquals(first.order.id, second.order.id)
        assertEquals(PaymentOrderStatus.EXPIRED, kit.order(first.order.id).status)
        assertEquals(PaymentOrderStatus.PENDING, second.order.status)
    }

    @Test
    fun `an abandoned order does not block a new one`() {
        val kit = PaymentLedgerKit()
        val first = kit.create(key = "tap-1")
        kit.orders.abandon("acc_1", first.order.id)

        val second = kit.create(key = "tap-2")

        assertNotEquals(first.order.id, second.order.id)
        assertEquals(2, kit.store.allOrders().size)
    }

    @Test
    fun `another item or another account is not blocked`() {
        val kit = PaymentLedgerKit()
        val first = kit.create(key = "tap-1")

        assertNotEquals(first.order.id, kit.create(key = "tap-2", itemRef = "cheer-5000").order.id)
        assertNotEquals(first.order.id, kit.create(key = "tap-3", accountId = "acc_2").order.id)
    }

    @Test
    fun `with the guard off two keys make two orders as before`() {
        val kit = PaymentLedgerKit(properties = PaymentProperties(openOrderGuard = PaymentProperties.OpenOrderGuard(enabled = false)))

        val first = kit.create(key = "tap-1")
        val second = kit.create(key = "tap-2")

        assertNotEquals(first.order.id, second.order.id)
    }
}
