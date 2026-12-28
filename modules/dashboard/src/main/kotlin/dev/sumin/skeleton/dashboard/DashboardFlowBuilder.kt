package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardCohortMember
import dev.sumin.skeleton.common.dashboard.DashboardCohortSource
import dev.sumin.skeleton.common.dashboard.DashboardFunnelStep
import dev.sumin.skeleton.dashboard.web.DashboardFlowLinkResponse
import dev.sumin.skeleton.dashboard.web.DashboardFlowNodeResponse
import dev.sumin.skeleton.dashboard.web.DashboardFlowResponse

/**
 * 유입 흐름도 — 왼쪽 열은 출처(사람 많은 순 상위 [TOP], 나머지는 `(other)`, 출처 줄이 없는 계정은 `(unknown)`),
 * 오른쪽 열은 가장 멀리 간 단계(묶음 = 가입만, 그다음 계정 id 를 주는 단계 `order` 순). 한 사람은 띠 하나라 띠 합 = 묶음 크기.
 * 라벨은 영어 원문이다 — 화면이 `id` 로 현지화한다.
 */
internal object DashboardFlowBuilder {
    private const val TOP = 6
    private const val OTHER = "(other)"
    private const val UNKNOWN = "(unknown)"
    private val COLUMNS = listOf("source", "reached")

    /** [steps] 는 이미 `order` 순이다 */
    fun build(source: DashboardCohortSource, cohort: List<DashboardCohortMember>, steps: List<DashboardFunnelStep>, segmentOf: Map<String, String>): DashboardFlowResponse {
        val named = steps.mapNotNull { step -> step.reachedAccounts(cohort)?.let { step to it } }
        fun furthest(accountId: String) = named.lastOrNull { accountId in it.second }?.first?.key ?: source.key

        val bySegment = cohort.mapNotNull { segmentOf[it.accountId] }.groupingBy { it }.eachCount()
        val ranked = bySegment.keys.sortedWith(compareByDescending<String> { bySegment.getValue(it) }.thenBy { it })
        val top = ranked.take(TOP)
        val topSet = top.toSet()
        fun left(accountId: String) = when (val segment = segmentOf[accountId]) {
            null -> UNKNOWN
            in topSet -> segment
            else -> OTHER
        }

        val counts = cohort.groupingBy { left(it.accountId) to furthest(it.accountId) }.eachCount()
        val leftOrder = top + listOf(OTHER, UNKNOWN).filter { key -> counts.keys.any { it.first == key } }
        val rightOrder = listOf(source.key to source.label) + named.map { it.first.key to it.first.label }

        val nodes = leftOrder.map { DashboardFlowNodeResponse("source:$it", "source", label(it)) } +
            rightOrder.map { (key, label) -> DashboardFlowNodeResponse("reached:$key", "reached", label) }
        val links = leftOrder.flatMap { l ->
            rightOrder.mapNotNull { (r, _) -> counts[l to r]?.let { DashboardFlowLinkResponse("source:$l", "reached:$r", it.toLong()) } }
        }
        return DashboardFlowResponse("OK", COLUMNS, nodes, links)
    }

    fun empty(status: String) = DashboardFlowResponse(status, COLUMNS, emptyList(), emptyList())

    private fun label(segment: String) = when (segment) {
        OTHER -> "Other"
        UNKNOWN -> "Unknown source"
        else -> segment
    }
}
