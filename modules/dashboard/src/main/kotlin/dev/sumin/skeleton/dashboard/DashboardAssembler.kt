package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardAmount
import dev.sumin.skeleton.common.dashboard.DashboardCohortMember
import dev.sumin.skeleton.common.dashboard.DashboardCohortSegments
import dev.sumin.skeleton.common.dashboard.DashboardFreshness
import dev.sumin.skeleton.common.dashboard.DashboardFunnel
import dev.sumin.skeleton.common.dashboard.DashboardFunnelStep
import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardMetric
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardRanking
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.common.dashboard.DashboardUnit
import dev.sumin.skeleton.common.dashboard.DashboardWaterfall
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallCurrency
import dev.sumin.skeleton.dashboard.web.DashboardFlowResponse
import dev.sumin.skeleton.dashboard.web.DashboardFreshnessResponse
import dev.sumin.skeleton.dashboard.web.DashboardFunnelReferenceResponse
import dev.sumin.skeleton.dashboard.web.DashboardFunnelResponse
import dev.sumin.skeleton.dashboard.web.DashboardFunnelStepResponse
import dev.sumin.skeleton.dashboard.web.DashboardHeatmapResponse
import dev.sumin.skeleton.dashboard.web.DashboardMetricResponse
import dev.sumin.skeleton.dashboard.web.DashboardOverviewResponse
import dev.sumin.skeleton.dashboard.web.DashboardPointResponse
import dev.sumin.skeleton.dashboard.web.DashboardPreviousResponse
import dev.sumin.skeleton.dashboard.web.DashboardRangeResponse
import dev.sumin.skeleton.dashboard.web.DashboardRankingResponse
import dev.sumin.skeleton.dashboard.web.DashboardWaterfallCurrencyResponse
import dev.sumin.skeleton.dashboard.web.DashboardWaterfallResponse
import java.time.Duration
import java.time.Instant
import org.slf4j.LoggerFactory

/**
 * 기여 빈(타일 · 순위 · 퍼널 · 매출 계단)을 모아 C1 응답으로 조립한다. 계산은 [DashboardCache] 를 지나므로 같은 범위를 여러 번 물어도 기여는 캐시 주기당 한 번 불린다.
 * 기여가 예외를 던져도 그 카드만 `ERROR` 로 두고 나머지를 돌려준다 (로그에는 예외 종류만 — 메시지에 비밀이 있을 수 있다).
 */
class DashboardAssembler(
    private val metrics: () -> List<DashboardMetric>,
    private val rankings: () -> List<DashboardRanking>,
    private val funnel: () -> DashboardFunnel?,
    private val cache: DashboardCache,
    private val currency: () -> String,
    private val funnelTtl: Duration = Duration.ofMinutes(5),
    private val maxCohort: Int = 50_000,
    private val segments: () -> DashboardCohortSegments? = { null },
    private val waterfall: () -> DashboardWaterfall? = { null },
    private val targets: () -> Map<String, DashboardTarget> = { emptyMap() },
    private val targetsAvailable: () -> Boolean = { false },
    private val now: () -> Instant = Instant::now,
) {
    fun overview(period: DashboardPeriod, compare: Boolean): DashboardOverviewResponse {
        val tiles = metrics().sortedWith(compareBy({ it.order }, { it.key }))
        val saved = targets()
        val canSet = targetsAvailable()
        val responses = tiles.map { metric(it, period, compare, saved[it.key], canSet) }
        val cohort = cohortResult(period.range)
        return DashboardOverviewResponse(
            range = DashboardRangeResponse(period.fromDate.toString(), period.toDate.toString(), period.zone.id, period.interval),
            previous = if (compare) DashboardPreviousResponse(period.previousFromDate.toString(), period.previousToDate.toString()) else null,
            metrics = responses,
            rankings = rankings().sortedWith(compareBy({ it.group }, { it.order }, { it.key })).map { ranking(it, period.range, OVERVIEW_ROWS) },
            funnel = cohort?.let { (definition, counts) -> funnel(definition, counts, responses) },
            waterfall = waterfall(period.range),
            flow = cohort?.second?.let(::flow),
        )
    }

    /**
     * 요일 × 시간 히트맵 — 범위를 지금에서 잘라 `series(range, HOUR)` 를 한 번 읽고 대시보드 시간대의 (요일, 시) 칸에 접는다.
     * 모르는 키 · 시간별이 아닌 타일은 `DASHBOARD.HEATMAP_NOT_FOUND`. 캐시 키는 자르기 전 범위라 같은 기간은 캐시 주기당 한 번 읽는다
     */
    fun heatmap(key: String, period: DashboardPeriod): DashboardHeatmapResponse {
        val m = metrics().firstOrNull { it.key == key && it.hourly }
            ?: throw DashboardException(DashboardErrorCode.HEATMAP_NOT_FOUND, "Unknown hourly metric: $key")
        val cached = cache.get("h|${m.key}|${period.range.from}|${period.range.to}", cacheable = ::cacheable) {
            val range = DashboardHeatmap.cut(period.range, now())
            if (range == null) DashboardResult(DashboardResult.Status.OK, emptyList()) else safe(m.key) { m.series(range, DashboardInterval.HOUR) }
        }
        val result = cached.value
        val grid = if (result.status == DashboardResult.Status.OK) DashboardHeatmap.fold(result.data.orEmpty(), period.zone) else DashboardHeatmap.EMPTY
        return DashboardHeatmapResponse(m.key, period.zone.id, result.status, freshness(cached), grid.totals, grid.hours)
    }

    /** 「전체 보기」 — 없는 키는 `DASHBOARD.RANKING_NOT_FOUND` */
    fun ranking(key: String, period: DashboardPeriod, limit: Int): DashboardRankingResponse {
        val ranking = rankings().firstOrNull { it.key == key }
            ?: throw DashboardException(DashboardErrorCode.RANKING_NOT_FOUND, "Unknown ranking: $key")
        return ranking(ranking, period.range, limit)
    }

    private fun metric(m: DashboardMetric, period: DashboardPeriod, compare: Boolean, target: DashboardTarget?, canSet: Boolean): DashboardMetricResponse {
        val current = value(m, period.range)
        val withPrevious = compare && m.comparable
        var previous = if (withPrevious) value(m, period.previous).value else null
        var amounts = amounts(m, current.value)
        var previousAmounts = previous?.takeIf { it.status == DashboardResult.Status.OK }?.let { amounts(m, it) }
        if (m.unit == DashboardUnit.MONEY && current.value.status == DashboardResult.Status.OK) {
            // 돈이 없는 기간은 빈 목록이 아니라 0 한 줄 — 통화는 이번 기간의 첫 통화(이번엔 없고 직전만 비었을 때), 없으면 설정 통화(직전 기간과 같은 통화라 증감이 비교된다),
            // 없으면 저장된 목표 통화(설정 통화가 비어도 0 과 진도를 낸다), 그것도 없으면 직전 기간의 통화 (모두 없으면 통화를 모른다: 빈 목록)
            if (amounts.isEmpty() || previousAmounts?.isEmpty() == true) {
                val zero = amounts.firstOrNull()?.currency
                    ?: currency().ifBlank { null }
                    ?: target?.takeIf { m.additive }?.currency
                    ?: previousAmounts?.firstOrNull()?.currency
                    ?: value(m, period.previous).value.takeIf { it.status == DashboardResult.Status.OK }?.let { amounts(m, it) }?.firstOrNull()?.currency
                if (zero != null) {
                    if (amounts.isEmpty()) amounts = listOf(DashboardAmount(0, zero))
                    if (previousAmounts?.isEmpty() == true) previousAmounts = listOf(DashboardAmount(0, zero))
                }
            }
        }
        // 그래프 통화는 한 번만 정한다: 타일의 첫 통화. 이번 · 직전 기간이 같은 통화로 그려진다
        val seriesCurrency = if (m.unit == DashboardUnit.MONEY) amounts.firstOrNull()?.currency else null
        return DashboardMetricResponse(
            key = m.key,
            label = m.label,
            unit = m.unit,
            source = m.source,
            status = current.value.status,
            freshness = freshness(current),
            value = amounts,
            previousValue = previousAmounts,
            series = points(m, period.range, period, seriesCurrency),
            previousSeries = if (withPrevious && previousAmounts != null) points(m, period.previous, period, seriesCurrency) else null,
            link = m.link,
            // 돈 타일은 첫 통화가 목표 통화와 같을 때만(통화를 모르면 없음). 기여가 additive 를 내렸으면 남은 목표도 싣지 않는다
            target = target?.takeIf { m.additive }?.let { DashboardTargets.periodTarget(it, period, seriesCurrency) },
            // 저장소(dashboard-jdbc)가 없으면 넣어도 404 라 단추를 내지 않는다
            canSetTarget = m.additive && canSet,
            hourly = m.hourly,
        )
    }

    private fun value(m: DashboardMetric, range: DashboardRange): Cached<DashboardResult<List<DashboardAmount>>> =
        cache.get("m|${m.key}|v|${range.from}|${range.to}", cacheable = ::cacheable) {
            safe(m.key) { m.value(range) }
        }

    private fun points(m: DashboardMetric, range: DashboardRange, period: DashboardPeriod, seriesCurrency: String?): List<DashboardPointResponse> {
        val result = cache.get("m|${m.key}|s|${range.from}|${range.to}|${period.interval}|${seriesCurrency.orEmpty()}", cacheable = ::cacheable) {
            safe(m.key) { m.series(range, period.interval, seriesCurrency) }
        }.value
        return if (result.status == DashboardResult.Status.OK) result.data.orEmpty().map { DashboardPointResponse(it.at, it.value) } else emptyList()
    }

    private fun ranking(r: DashboardRanking, range: DashboardRange, limit: Int): DashboardRankingResponse {
        val cached = cache.get("r|${r.key}|${range.from}|${range.to}|$limit", cacheable = ::cacheable) {
            safe(r.key) { r.top(range, limit) }
        }
        val result = cached.value
        return DashboardRankingResponse(
            key = r.key,
            group = r.group,
            label = r.label,
            source = r.source,
            status = result.status,
            freshness = freshness(cached),
            columns = r.columns,
            rows = if (result.status == DashboardResult.Status.OK) result.data.orEmpty() else emptyList(),
        )
    }

    /**
     * 퍼널과 흐름도가 같은 묶음을 한 번만 읽는다(캐시 한 칸). 흐름도는 묶음을 칸으로 나누는 빈이 있을 때만 계산하고,
     * 그 계산이 실패해도 퍼널은 그대로 센다(흐름도만 `ERROR`, 그 결과는 [FLOW_FAILURE_TTL] 만 담는다).
     */
    private fun cohortResult(range: DashboardRange): Pair<DashboardFunnel, FunnelResult>? {
        val definition = funnel() ?: return null
        val segments = segments()
        val ttlOf = { r: FunnelResult -> if ((r as? FunnelResult.Counted)?.flow?.status == "ERROR") FLOW_FAILURE_TTL else funnelTtl }
        val counts = cache.get("f|${range.from}|${range.to}|${segments?.key.orEmpty()}", ttl = funnelTtl, ttlOf = ttlOf, cacheable = { it !is FunnelResult.Failed }) {
            try {
                val cohort = definition.cohort.members(range, maxCohort)
                if (cohort.size > maxCohort) {
                    FunnelResult.TooLarge(flow = segments != null)
                } else {
                    val steps = definition.steps.sortedWith(compareBy({ it.order }, { it.key }))
                    // 흐름도가 있으면 계정 id 를 주는 단계는 한 번만 읽고 그 크기를 퍼널 수로 쓴다 — 두 번 읽으면 그 사이 시차로 퍼널과 흐름도가 어긋난다
                    // 계정 id 읽기가 실패한 단계는 흐름도만 ERROR 로 두고, 퍼널 수는 reached 로 센다(단계를 조용히 빼지 않는다)
                    var accountsFailed = false
                    val accounts = steps.map { step ->
                        if (segments == null) return@map null
                        try {
                            step.reachedAccounts(cohort)
                        } catch (e: Exception) {
                            log.warn("Dashboard flow step failed: {} {}", step.key, e.javaClass.simpleName)
                            log.debug("Dashboard flow step failure", e)
                            accountsFailed = true
                            null
                        }
                    }
                    val reached = steps.mapIndexed { i, step -> step to (accounts[i]?.size?.toLong() ?: step.reached(cohort)) }
                    val named = steps.mapIndexedNotNull { i, step -> accounts[i]?.let { step to it } }
                    val flow = segments?.let { if (accountsFailed) DashboardFlowBuilder.empty("ERROR") else flowOf(definition, cohort, named, it) }
                    FunnelResult.Counted(cohort.size.toLong(), reached, flow)
                }
            } catch (e: Exception) {
                log.warn("Dashboard funnel failed: {}", e.javaClass.simpleName)
                log.debug("Dashboard funnel failure", e)
                FunnelResult.Failed(flow = segments != null)
            }
        }.value
        return definition to counts
    }

    private fun flowOf(definition: DashboardFunnel, cohort: List<DashboardCohortMember>, named: List<Pair<DashboardFunnelStep, Set<String>>>, segments: DashboardCohortSegments): DashboardFlowResponse =
        try {
            DashboardFlowBuilder.build(definition.cohort, cohort, named, segments.segmentOf(cohort))
        } catch (e: Exception) {
            log.warn("Dashboard flow failed: {}", e.javaClass.simpleName)
            log.debug("Dashboard flow failure", e)
            DashboardFlowBuilder.empty("ERROR")
        }

    private fun flow(counts: FunnelResult): DashboardFlowResponse? = when (counts) {
        is FunnelResult.Counted -> counts.flow
        is FunnelResult.TooLarge -> if (counts.flow) DashboardFlowBuilder.empty("TOO_LARGE") else null
        is FunnelResult.Failed -> if (counts.flow) DashboardFlowBuilder.empty("ERROR") else null
    }

    private fun funnel(definition: DashboardFunnel, counts: FunnelResult, tiles: List<DashboardMetricResponse>): DashboardFunnelResponse {
        val counted = when (counts) {
            is FunnelResult.Counted -> counts
            is FunnelResult.TooLarge -> return DashboardFunnelResponse("TOO_LARGE", emptyList(), null)
            is FunnelResult.Failed -> return DashboardFunnelResponse("ERROR", emptyList(), null)
        }
        val size = counted.size
        val reference = definition.referenceMetricKey?.let { key ->
            val tile = tiles.firstOrNull { it.key == key && it.status == DashboardResult.Status.OK } ?: return@let null
            val visits = tile.value.firstOrNull()?.amount ?: return@let null
            DashboardFunnelReferenceResponse(tile.key, tile.label, visits, if (visits > 0) size.toDouble() / visits else 0.0)
        }
        return DashboardFunnelResponse(
            status = "OK",
            steps = listOf(DashboardFunnelStepResponse(definition.cohort.key, definition.cohort.label, size, if (size > 0) 1.0 else 0.0)) +
                counted.reached.map { (step, n) -> DashboardFunnelStepResponse(step.key, step.label, n, if (size > 0) n.toDouble() / size else 0.0) },
            reference = reference,
        )
    }

    /** 매출 계단 — 기여 그대로, 통화 순서만 정한다(설정 통화 먼저, 그다음 순매출 절댓값이 큰 순). 실패는 이 카드만 `ERROR` */
    private fun waterfall(range: DashboardRange): DashboardWaterfallResponse? {
        val w = waterfall() ?: return null
        val cached = cache.get("w|${w.key}|${range.from}|${range.to}", cacheable = ::cacheable) { safe(w.key) { w.steps(range) } }
        val result = cached.value
        val currencies = if (result.status == DashboardResult.Status.OK) result.data.orEmpty() else emptyList()
        val net = { c: DashboardWaterfallCurrency -> c.steps.firstOrNull { it.key == "net" }?.amount ?: 0L }
        return DashboardWaterfallResponse(
            w.key, w.label, w.link, result.status, freshness(cached),
            currencies.sortedWith(compareBy<DashboardWaterfallCurrency> { it.currency != currency() }.thenByDescending { kotlin.math.abs(net(it)) })
                .map { DashboardWaterfallCurrencyResponse(it.currency, it.steps) },
        )
    }

    private sealed interface FunnelResult {
        class Counted(val size: Long, val reached: List<Pair<DashboardFunnelStep, Long>>, val flow: DashboardFlowResponse?) : FunnelResult
        /** [flow] — 흐름도도 그려야 했나(칸 빈이 있었나) */
        class TooLarge(val flow: Boolean) : FunnelResult
        class Failed(val flow: Boolean) : FunnelResult
    }

    /** 돈은 설정 통화가 먼저, 나머지는 금액(절댓값)이 큰 순 — 첫 줄 통화가 그래프 통화다. 돈이 아니거나 숫자가 없으면 그대로 */
    private fun amounts(m: DashboardMetric, result: DashboardResult<List<DashboardAmount>>): List<DashboardAmount> {
        if (result.status != DashboardResult.Status.OK) return emptyList()
        val data = result.data.orEmpty()
        if (m.unit != DashboardUnit.MONEY) return data
        return data.sortedWith(compareBy<DashboardAmount> { it.currency != currency() }.thenByDescending { kotlin.math.abs(it.amount) })
    }

    private fun <T> freshness(cached: Cached<DashboardResult<T>>): DashboardFreshnessResponse? {
        val result = cached.value
        val f = result.freshness ?: if (result.status == DashboardResult.Status.OK) DashboardFreshness(DashboardFreshness.Kind.LIVE, cached.computedAt) else null
        return f?.let { DashboardFreshnessResponse(it.kind, it.asOf) }
    }

    private fun <T> cacheable(result: DashboardResult<T>) = result.status != DashboardResult.Status.ERROR

    private fun <T> safe(key: String, call: () -> DashboardResult<T>): DashboardResult<T> =
        try {
            call()
        } catch (e: Exception) {
            log.warn("Dashboard card {} failed: {}", key, e.javaClass.simpleName)
            log.debug("Dashboard card {} failure", key, e)
            DashboardResult(DashboardResult.Status.ERROR)
        }

    private companion object {
        const val OVERVIEW_ROWS = 10

        /** 흐름도만 실패한 묶음의 수명 — 다른 소스의 실패 캐시와 같은 60초(새로 고칠 때마다 다시 세지 않되 퍼널 5분을 붙잡지 않는다) */
        val FLOW_FAILURE_TTL: Duration = Duration.ofSeconds(60)
        val log = LoggerFactory.getLogger(DashboardAssembler::class.java)
    }
}
