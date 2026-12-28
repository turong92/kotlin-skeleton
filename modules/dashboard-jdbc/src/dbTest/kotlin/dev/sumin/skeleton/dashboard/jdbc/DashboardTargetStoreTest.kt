package dev.sumin.skeleton.dashboard.jdbc

import dev.sumin.skeleton.dashboard.DashboardTarget
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** 목표 표: 넣기 · 덮기(한 줄) · 지우기(멱등) · 통화 null · 시각 마이크로초까지. 두 방언 */
class DashboardTargetStoreTest {
    private val store = DashboardDb.targets
    private val at = Instant.parse("2026-12-29T01:02:03.123456Z")

    @BeforeTest
    fun clean() {
        DashboardDb.jdbc.update("delete from dashboard_targets", emptyMap<String, Any>())
    }

    @Test
    fun `saving twice keeps one row with the last value, delete is idempotent`() {
        store.save(DashboardTarget("payment.net-revenue", 100_000, "KRW", "acc_a", at))
        store.save(DashboardTarget("account.signed-up", 5, null, "acc_a", at))
        store.save(DashboardTarget("payment.net-revenue", 250_000, "KRW", "acc_b", at.plusSeconds(60)))

        assertEquals(
            listOf(
                DashboardTarget("account.signed-up", 5, null, "acc_a", at),
                DashboardTarget("payment.net-revenue", 250_000, "KRW", "acc_b", at.plusSeconds(60)),
            ),
            store.all(),
        )

        store.delete("payment.net-revenue")
        store.delete("payment.net-revenue")
        assertEquals(listOf("account.signed-up"), store.all().map { it.metricKey })
    }

    @Test
    fun `metric keys that differ only in case are two rows`() {
        store.save(DashboardTarget("t.Count", 1, null, "acc_a", at))
        store.save(DashboardTarget("t.count", 2, null, "acc_a", at))

        assertEquals(listOf(1L, 2L), store.all().sortedBy { it.perDay }.map { it.perDay })
    }
}
