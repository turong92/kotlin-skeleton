package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardCohortMember
import dev.sumin.skeleton.common.dashboard.DashboardCohortSegments
import dev.sumin.skeleton.common.dashboard.DashboardCohortSource
import dev.sumin.skeleton.common.dashboard.DashboardFunnel
import dev.sumin.skeleton.common.dashboard.DashboardFunnelStep
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.dashboard.web.DashboardFlowResponse
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 유입 흐름도 — 출처(상위 6 · 그 밖 · 모름) → 가장 멀리 간 단계. 한 사람이 한 띠에만 들어 띠 합 = 묶음 크기 */
class DashboardFlowTest {
    private val zone = ZoneId.of("Asia/Seoul")
    private val period = DashboardRangeParser(zone) { Instant.parse("2026-10-26T03:00:00Z") }.parse("2026-10-20", "2026-10-26")

    private fun cohort(vararg ids: String) = object : DashboardCohortSource {
        override val key = "account.signed-up"
        override val label = "Signed up"
        override fun members(range: DashboardRange, limit: Int) = ids.map { DashboardCohortMember(it, Instant.EPOCH) }.take(limit + 1)
    }

    private fun step(key: String, order: Int, accounts: Set<String>?) = object : DashboardFunnelStep {
        override val key = key
        override val label = key.replaceFirstChar { it.uppercase() }
        override val order = order
        override fun reached(cohort: List<DashboardCohortMember>) = (accounts ?: emptySet()).count { id -> cohort.any { it.accountId == id } }.toLong()
        override fun reachedAccounts(cohort: List<DashboardCohortMember>) = accounts
    }

    private fun segments(map: Map<String, String>) = object : DashboardCohortSegments {
        override val key = "account.signup-source"
        override val label = "Sign-up source"
        override fun segmentOf(cohort: List<DashboardCohortMember>) = map
    }

    private fun flow(funnel: DashboardFunnel?, segments: DashboardCohortSegments?, maxCohort: Int = 50_000): DashboardFlowResponse? =
        DashboardAssembler({ emptyList() }, { emptyList() }, { funnel }, DashboardCache(Duration.ZERO), { "" }, Duration.ZERO, maxCohort, { segments }) { null }
            .overview(period, compare = false).flow

    private fun DashboardFlowResponse.link(from: String, to: String) = links.firstOrNull { it.from == from && it.to == to }?.value

    @Test
    fun `every member is one band to the furthest step - the bands add up to the cohort`() {
        val funnel = DashboardFunnel(cohort("a", "b", "c", "d"), listOf(step("active", 20, setOf("b", "c")), step("paid", 30, setOf("c", "d"))))
        val f = flow(funnel, segments(mapOf("a" to "ads", "b" to "ads", "c" to "ads", "d" to "news")))!!

        assertEquals("OK", f.status)
        assertEquals(4L, f.links.sumOf { it.value })
        assertEquals(1L, f.link("source:ads", "reached:account.signed-up"))
        assertEquals(1L, f.link("source:ads", "reached:active"))
        assertEquals(1L, f.link("source:ads", "reached:paid"))
        assertEquals(1L, f.link("source:news", "reached:paid"), "paid but never active is still 「paid」 - the furthest step wins")
        assertEquals(listOf("reached:account.signed-up", "reached:active", "reached:paid"), f.nodes.filter { it.column == "reached" }.map { it.id })
        assertEquals(listOf("source", "reached"), f.columns)
    }

    @Test
    fun `a step without account ids is left out of the flow but stays in the funnel`() {
        val funnel = DashboardFunnel(cohort("a", "b"), listOf(step("app", 10, null), step("paid", 30, setOf("b"))))
        val response = DashboardAssembler({ emptyList() }, { emptyList() }, { funnel }, DashboardCache(Duration.ZERO), { "" }, Duration.ZERO, 50_000, { segments(emptyMap()) }) { null }
            .overview(period, compare = false)

        assertEquals(listOf("reached:account.signed-up", "reached:paid"), response.flow!!.nodes.filter { it.column == "reached" }.map { it.id })
        assertEquals(listOf("account.signed-up", "app", "paid"), response.funnel!!.steps.map { it.key })
    }

    @Test
    fun `seven sources are the top six and one other, and members without a source row are unknown`() {
        val ids = (1..9).map { "m$it" }
        val sources = mapOf("m1" to "s1", "m2" to "s1", "m3" to "s2", "m4" to "s3", "m5" to "s4", "m6" to "s5", "m7" to "s6", "m8" to "s7")   // m9 은 줄 없음
        val f = flow(DashboardFunnel(cohort(*ids.toTypedArray()), emptyList()), segments(sources))!!

        val left = f.nodes.filter { it.column == "source" }
        assertEquals(listOf("source:s1", "source:s2", "source:s3", "source:s4", "source:s5", "source:s6", "source:(other)", "source:(unknown)"), left.map { it.id })
        assertEquals(listOf("Other", "Unknown source"), left.takeLast(2).map { it.label })
        assertEquals(1L, f.link("source:(other)", "reached:account.signed-up"))
        assertEquals(1L, f.link("source:(unknown)", "reached:account.signed-up"))
        assertEquals(9L, f.links.sumOf { it.value })
    }

    @Test
    fun `a cohort over the cap makes the flow too large as well`() {
        val f = flow(DashboardFunnel(cohort("a", "b", "c", "d"), emptyList()), segments(emptyMap()), maxCohort = 3)!!

        assertEquals("TOO_LARGE", f.status)
        assertEquals(emptyList(), f.links)
    }

    @Test
    fun `no segments bean (signup source switched off) or no funnel means no flow card`() {
        assertNull(flow(DashboardFunnel(cohort("a"), emptyList()), segments = null))
        assertNull(flow(funnel = null, segments = segments(emptyMap())))
    }

    @Test
    fun `failing segments make only the flow an error - the funnel is still counted`() {
        val broken = object : DashboardCohortSegments {
            override val key = "x"
            override val label = "X"
            override fun segmentOf(cohort: List<DashboardCohortMember>): Map<String, String> = error("db down")
        }
        val response = DashboardAssembler({ emptyList() }, { emptyList() }, { DashboardFunnel(cohort("a"), emptyList()) }, DashboardCache(Duration.ZERO), { "" }, Duration.ZERO, 50_000, { broken }) { null }
            .overview(period, compare = false)

        assertEquals("ERROR", response.flow!!.status)
        assertEquals("OK", response.funnel!!.status)
    }

    @Test
    fun `a step that gives account ids is read once - the funnel count and the flow come from the same read`() {
        var reads = 0
        val drifting = object : DashboardFunnelStep {
            override val key = "paid"
            override val label = "Paid"
            override val order = 30
            override fun reached(cohort: List<DashboardCohortMember>): Long = error("the count comes from reachedAccounts")
            override fun reachedAccounts(cohort: List<DashboardCohortMember>) = if (reads++ == 0) setOf("a", "b") else setOf("a", "b", "c")
        }
        val response = DashboardAssembler({ emptyList() }, { emptyList() }, { DashboardFunnel(cohort("a", "b", "c"), listOf(drifting)) }, DashboardCache(Duration.ZERO), { "" }, Duration.ZERO, 50_000, { segments(emptyMap()) }) { null }
            .overview(period, compare = false)

        assertEquals(1, reads)
        assertEquals(2L, response.funnel!!.steps.single { it.key == "paid" }.reached)
        assertEquals(2L, response.flow!!.links.filter { it.to == "reached:paid" }.sumOf { it.value })
    }

    @Test
    fun `a step whose account ids fail makes only the flow an error - the funnel counts that step with reached`() {
        val failing = object : DashboardFunnelStep {
            override val key = "paid"
            override val label = "Paid"
            override val order = 30
            override fun reached(cohort: List<DashboardCohortMember>): Long = 1
            override fun reachedAccounts(cohort: List<DashboardCohortMember>): Set<String> = error("db down")
        }
        val funnel = DashboardFunnel(cohort("a", "b"), listOf(step("active", 20, setOf("a", "b")), failing))
        val response = DashboardAssembler({ emptyList() }, { emptyList() }, { funnel }, DashboardCache(Duration.ZERO), { "" }, Duration.ZERO, 50_000, { segments(emptyMap()) }) { null }
            .overview(period, compare = false)

        assertEquals("OK", response.funnel!!.status)
        assertEquals(listOf(2L, 2L, 1L), response.funnel!!.steps.map { it.reached }, "the failing step is still counted, not dropped")
        assertEquals("ERROR", response.flow!!.status)
        assertEquals(emptyList(), response.flow!!.links)
    }

    @Test
    fun `a flow error is kept only for a short while, not for the funnel's five minutes`() {
        var nanos = 0L
        var calls = 0
        val flaky = object : DashboardCohortSegments {
            override val key = "x"
            override val label = "X"
            override fun segmentOf(cohort: List<DashboardCohortMember>): Map<String, String> = if (calls++ == 0) error("db down") else emptyMap()
        }
        val assembler = DashboardAssembler({ emptyList() }, { emptyList() }, { DashboardFunnel(cohort("a"), emptyList()) }, DashboardCache(Duration.ofMinutes(5), nanoTime = { nanos }), { "" }, Duration.ofMinutes(5), 50_000, { flaky }) { null }

        assertEquals("ERROR", assembler.overview(period, compare = false).flow!!.status)
        assertEquals("ERROR", assembler.overview(period, compare = false).flow!!.status, "an error is cached briefly - no recount on every refresh")
        nanos += Duration.ofSeconds(61).toNanos()
        assertEquals("OK", assembler.overview(period, compare = false).flow!!.status)
        assertEquals(2, calls)
    }
}
