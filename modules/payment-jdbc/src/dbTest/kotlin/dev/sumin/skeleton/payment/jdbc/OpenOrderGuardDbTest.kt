package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.payment.PaymentOrderStatus
import java.time.Duration
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * 같은 품목의 열린 주문은 하나(`open_item_key` 유니크) - 여러 대가 **키가 다른** 같은 품목 주문을 같은 순간에 만들어도 줄은 하나이고 모두 그 주문을 받는다.
 * 이기는 것은 DB 의 유니크뿐이다(프로세스 안 락이 없다). 끝난 주문은 표시가 지워져 새 주문을 막지 않는다.
 */
class OpenOrderGuardDbTest {
    @BeforeTest
    fun clean() = PaymentDb.clean()

    private fun openOrders(): Long = PaymentDb.count("select count(*) from payment_orders where open_item_key is not null")

    @Test
    fun `three instances creating the same item with different keys at once make one order and everyone gets it`() {
        LedgerCluster().use { c ->
            repeat(ROUNDS) { round ->
                val account = "acc_open_$round"
                val results = c.raceAcross(4) { inst, i -> inst.create("k-${inst.name}-$i", accountId = account).order.id }

                assertTrue(results.all { it.second.isSuccess }, "round $round: " + results.mapNotNull { it.second.exceptionOrNull() })
                assertEquals(1, results.map { it.second.getOrThrow() }.toSet().size, "round $round: one order for everyone")
                assertEquals(1L, PaymentDb.count("select count(*) from payment_orders where account_id = :a", "a" to account), "round $round")
            }
        }
    }

    @Test
    fun `an order past its checkout deadline is closed by the next create and its mark is cleared`() {
        LedgerCluster().use { c ->
            val first = c.instances[0].create("k1").order
            c.setClocks(c.instances[0].time.now().plus(Duration.ofMinutes(31)))

            val second = c.instances[1].create("k2").order

            assertNotEquals(first.id, second.id)
            assertEquals(PaymentOrderStatus.EXPIRED, c.instances[0].order(first.id).status)
            assertEquals(1L, openOrders(), "only the new order carries the open-item mark")
        }
    }

    private companion object {
        const val ROUNDS = 5
    }
}
