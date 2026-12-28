package dev.sumin.skeleton.dashboard.cloudflare

import dev.sumin.skeleton.common.dashboard.DashboardBuckets
import dev.sumin.skeleton.common.logging.LogMasker
import dev.sumin.skeleton.common.dashboard.DashboardFreshness
import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardPoint
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardRow
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.dashboard.Cached
import dev.sumin.skeleton.dashboard.DailySeries
import dev.sumin.skeleton.dashboard.DashboardCache
import dev.sumin.skeleton.dashboard.DashboardDailyRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.slf4j.LoggerFactory

/** 표(`dashboard_daily`)의 `source` 와 종류 이름 — 적재기와 카드가 같은 이름으로 읽고 쓴다 */
object CloudflareKinds {
    const val SOURCE = "cloudflare"
    const val VISITS = "visits"
    const val PAGEVIEWS = "pageviews"
    const val REFERRER = "referrer"
    const val PATH = "path"
    const val COUNTRY = "country"
    const val DEVICE = "device"
    const val VISITS_HOUR = "visits_hour"
    const val PAGEVIEWS_HOUR = "pageviews_hour"

    /** 시간별 종류 — 차원은 대시보드 시간대의 시 `00` ~ `23` */
    fun hourKind(kind: String) = if (kind == VISITS) VISITS_HOUR else PAGEVIEWS_HOUR

    /**
     * 시간대가 UTC 와 정시 단위로만 어긋나는가(지금 쓰는 표준 · 여름시간 오프셋 모두). 아니면(30 · 45분 차이) Cloudflare 의 UTC 한 시가 대시보드의 두 시에 걸려
     * 나눌 수 없으므로 시간별 적재와 `hourly` 를 끈다. 옛 지방시(LMT) 같은 지난 오프셋은 보지 않는다
     */
    fun wholeHours(zone: ZoneId): Boolean {
        val rules = zone.rules
        val offsets = buildList {
            if (rules.isFixedOffset) add(rules.getOffset(Instant.EPOCH))
            rules.transitions.lastOrNull()?.let { add(it.offsetAfter) }
            rules.transitionRules.forEach { add(it.standardOffset); add(it.offsetBefore); add(it.offsetAfter) }
        }
        return offsets.all { it.totalSeconds % 3600 == 0 }
    }

    /** 경로는 쿼리 문자열과 조각을 뗀다 — 적재분과 오늘 직접 질의분이 같은 키로 합쳐진다 */
    fun withoutQuery(path: String) = path.substringBefore('?').substringBefore('#')

    /**
     * 표에 쓰는 차원 값 — 빈 값은 전체 값(빈 문자열)과 섞이지 않게 이름을 준다: 유입은 「(direct)」(리퍼러 없음), 나머지는 「(none)」. 경로는 쿼리를 뗀다.
     * 경로는 요청 로그와 같은 규칙(`LogMasker.maskRequestPath` — 앱이 `LogMaskingContributor` 로 더한 주소 속 비밀 조각 규칙, 없으면 경로 그대로)을 거쳐 공유 링크 토큰 같은 값이 표 · 화면에 남지 않게 한다.
     * 적재분과 오늘 직접 질의분이 같은 키가 되도록 한 곳에서 정한다
     */
    fun dimension(kind: String, raw: String): String = when (kind) {
        REFERRER -> raw.ifBlank { "(direct)" }
        PATH -> LogMasker.current.maskRequestPath(withoutQuery(raw)).ifBlank { "(none)" }
        else -> raw.ifBlank { "(none)" }
    }

    /** 순위 줄의 값 — 유입 · 국가 · 기기는 방문, 경로는 페이지뷰. 방문이 0 인 줄(자기 사이트 안의 이동)은 순위에 넣지 않는다 */
    fun value(kind: String, row: CloudflareRow): Long = if (kind == PATH) row.pageviews else row.visits
}

/**
 * 카드가 읽는 길 하나: 어제까지는 일별 표(`DailySeries.past`), 오늘은 Cloudflare 를 직접(서버 캐시 `live-cache`, 프로젝트마다 한 번) — 둘을 합친다.
 * 화면 요청은 이 캐시를 지나므로 운영자가 여럿 열어도 외부 호출은 캐시 주기당 프로젝트당 한 번이다.
 * 표가 없는 앱(`dashboard-jdbc` 없음)에서 지난 날이 걸린 기간은 `NO_HISTORY`, 연결 정보가 비면 `NOT_CONNECTED`, 외부 호출이 실패하면 `ERROR`.
 */
class CloudflareSource(
    private val client: CloudflareAnalyticsClient,
    private val settings: CloudflareSettings,
    private val series: DailySeries,
    private val cache: DashboardCache,
    private val zone: () -> ZoneId,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun connected(): Boolean = settings.current().connected

    /** 방문 · 페이지뷰 타일이 요일 × 시간 히트맵에 나오는가 — 대시보드 시간대가 정시 단위일 때만 ([CloudflareKinds.wholeHours]) */
    fun hourly(): Boolean = CloudflareKinds.wholeHours(zone())

    /** 기간의 (방문, 페이지뷰) 합 */
    fun totals(range: DashboardRange): DashboardResult<Pair<Long, Long>> = compose(range) { split, past ->
        var visits = 0L
        var pageviews = 0L
        past(CloudflareKinds.VISITS).forEach { visits += it.value }
        past(CloudflareKinds.PAGEVIEWS).forEach { pageviews += it.value }
        val today = split.today?.let { live(it, listOf(CloudflareAnalyticsClient.Grouping.TOTAL)) }
        today?.value?.get(CloudflareAnalyticsClient.Grouping.TOTAL)?.forEach { visits += it.visits; pageviews += it.pageviews }
        Composed(visits to pageviews, today?.computedAt)
    }

    /** 그래프 점. 오늘 하루만 보면 시간별(직접), 그 밖에는 일별 표 + 오늘 합계를 오늘 칸에 */
    fun points(range: DashboardRange, interval: DashboardInterval, kind: String): DashboardResult<List<DashboardPoint>> = compose(range) { split, past ->
        val zone = zone()
        val samples = ArrayList<Pair<Instant, Long>>()
        var fetchedAt: Instant? = null
        // 하루 전체를 직접 시간별로 — 캐시 키가 날마다 하나라 범위 끝이 지금을 따라 움직여도 캐시 주기당 한 번 부른다. 범위 밖 시는 DashboardBuckets.series 가 버린다
        // 지난 날은 바뀌지 않으므로 [PAST_DAY_TTL] 동안 담는다(오늘은 live-cache)
        fun liveHours(day: LocalDate, ttl: java.time.Duration? = null) {
            val live = live(DashboardRange(day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant(), zone), listOf(CloudflareAnalyticsClient.Grouping.HOUR), ttl)
            live.value[CloudflareAnalyticsClient.Grouping.HOUR].orEmpty().forEach { row ->
                samples += Instant.parse(row.dimension) to if (kind == CloudflareKinds.VISITS) row.visits else row.pageviews
            }
            fetchedAt = fetchedAt?.let { minOf(it, live.computedAt) } ?: live.computedAt
        }
        if (interval == DashboardInterval.HOUR && split.pastFrom != null && CloudflareKinds.wholeHours(zone)) {
            // 지난 날의 시간 칸은 시간별 줄에서. 줄이 없는 날(적재 전 — 자정 ~ 새벽 적재, 실패가 이어진 날)은 Cloudflare 가 조회해 주는 최근 날이면 직접 읽고,
            // 그보다 오래된 날이 하나라도 걸리면 0 으로 채우지 않고 NO_HISTORY
            val hours = past(CloudflareKinds.hourKind(kind))
            val loaded = hours.mapTo(HashSet()) { it.day }
            val missing = generateSequence(split.pastFrom) { it.plusDays(1) }.takeWhile { !it.isAfter(split.pastTo) }.filter { it !in loaded }.toList()
            val oldest = series.today().minusDays(LIVE_LOOKBACK_DAYS)
            if (missing.any { it.isBefore(oldest) }) throw NoHistory()
            hours.forEach { samples += it.day.atTime(it.dimension.toInt(), 0).atZone(zone).toInstant() to it.value }
            missing.forEach { liveHours(it, PAST_DAY_TTL) }
        } else {
            past(kind).forEach { samples += it.day.atStartOfDay(zone).toInstant() to it.value }
        }
        val todayRange = split.today
        if (todayRange != null) {
            if (interval == DashboardInterval.HOUR) {
                liveHours(series.today())
            } else {
                val live = live(todayRange, listOf(CloudflareAnalyticsClient.Grouping.TOTAL))
                live.value[CloudflareAnalyticsClient.Grouping.TOTAL].orEmpty().forEach { samples += todayRange.from to if (kind == CloudflareKinds.VISITS) it.visits else it.pageviews }
                fetchedAt = live.computedAt
            }
        }
        // 시간대가 정시 단위가 아니면 지난 하루를 시간별로 달라고 해도 표에는 일별 값뿐이라 그날 한 점만 나온다
        Composed(DashboardBuckets.series(range, interval, samples) { it.sum() }, fetchedAt)
    }

    /** 순위 한 개 — 일별 표의 차원별 합 + 오늘 직접 질의, 큰 순 */
    fun top(range: DashboardRange, kind: String, grouping: CloudflareAnalyticsClient.Grouping, limit: Int): DashboardResult<List<DashboardRow>> =
        compose(range) { split, past ->
            val sums = HashMap<String, Long>()
            past(kind).forEach { if (it.dimension.isNotEmpty()) sums.merge(it.dimension, it.value, Long::plus) }
            val today = split.today?.let { live(it, listOf(grouping)) }
            today?.value?.get(grouping)?.forEach { row -> CloudflareKinds.value(kind, row).takeIf { it > 0 }?.let { sums.merge(CloudflareKinds.dimension(kind, row.dimension), it, Long::plus) } }
            Composed(sums.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).take(limit).map { DashboardRow(it.key, listOf(it.value)) }, today?.computedAt)
        }

    /** 하루치를 표에 옮길 값 — 적재기가 쓴다 (캐시를 거치지 않는다) */
    fun day(day: LocalDate, zone: ZoneId, hourly: Boolean = false): Map<CloudflareAnalyticsClient.Grouping, List<CloudflareRow>> {
        val from = day.atStartOfDay(zone).toInstant()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant()
        val groupings = listOf(
            CloudflareAnalyticsClient.Grouping.TOTAL, CloudflareAnalyticsClient.Grouping.REFERRER, CloudflareAnalyticsClient.Grouping.PATH,
            CloudflareAnalyticsClient.Grouping.COUNTRY, CloudflareAnalyticsClient.Grouping.DEVICE,
        )
        return client.query(settings.current(), from, to, if (hourly) groupings + CloudflareAnalyticsClient.Grouping.HOUR else groupings)
    }

    /** 외부 호출 결과(또는 실패)를 캐시한다 — 실패도 [FAILURE_TTL] 동안 담아 장애 중에 폴링마다 Cloudflare 를 다시 부르지 않는다 */
    private fun live(range: DashboardRange, groupings: List<CloudflareAnalyticsClient.Grouping>, ttl: java.time.Duration? = null): Cached<Map<CloudflareAnalyticsClient.Grouping, List<CloudflareRow>>> {
        val properties = settings.current()
        val okTtl = ttl ?: properties.liveCache
        val cached = cache.get<Outcome>(
            "cf|${properties.siteTag}|${range.from}|${range.to}|${groupings.joinToString { it.alias }}",
            ttl = properties.liveCache,
            ttlOf = { if (it.failed) FAILURE_TTL else okTtl },
        ) {
            try {
                Outcome(client.query(properties, range.from, range.to, groupings))
            } catch (e: Exception) {
                log.warn("Cloudflare analytics failed: {}", e.javaClass.simpleName)
                log.debug("Cloudflare analytics failure", e)
                Outcome(null)
            }
        }
        val data = cached.value.data ?: throw CloudflareCachedFailure()
        return Cached(data, cached.computedAt)
    }

    private class Outcome(val data: Map<CloudflareAnalyticsClient.Grouping, List<CloudflareRow>>?) {
        val failed: Boolean get() = data == null
    }

    private class Composed<T>(val data: T, val fetchedAt: Instant?)

    /** 연결 확인 → 지난 날(표) 읽기 → [body] → 신선도 붙이기. 예외는 `ERROR` 로 바꾼다 (로그에는 예외 종류만) */
    private fun <T> compose(
        range: DashboardRange,
        body: (DailySeries.Split, (String) -> List<DashboardDailyRow>) -> Composed<T>,
    ): DashboardResult<T> {
        if (!connected()) return DashboardResult(DashboardResult.Status.NOT_CONNECTED)
        val split = series.split(range)
        val pastCache = HashMap<String, DashboardResult<List<DashboardDailyRow>>>()
        var lastIngested: DashboardFreshness? = null
        val past = { kind: String ->
            val result = pastCache.getOrPut(kind) { series.past(CloudflareKinds.SOURCE, kind, split) }
            lastIngested = result.freshness
            if (result.status == DashboardResult.Status.NO_HISTORY) throw NoHistory()
            result.data.orEmpty()
        }
        return try {
            val composed = body(split, past)
            val freshness = composed.fetchedAt?.let { DashboardFreshness(DashboardFreshness.Kind.CACHED, it) } ?: lastIngested
            DashboardResult(DashboardResult.Status.OK, composed.data, freshness)
        } catch (e: NoHistory) {
            DashboardResult(DashboardResult.Status.NO_HISTORY)
        } catch (e: CloudflareCachedFailure) {
            DashboardResult(DashboardResult.Status.ERROR)   // 처음 실패는 이미 warn 으로 남겼다 — 캐시된 실패를 다시 던질 때는 로그하지 않는다
        } catch (e: Exception) {
            log.warn("Cloudflare analytics failed: {}", e.javaClass.simpleName)
            log.debug("Cloudflare analytics failure", e)
            DashboardResult(DashboardResult.Status.ERROR)
        }
    }

    private class NoHistory : RuntimeException(null, null, false, false)

    /** 이미 로그한 외부 호출 실패가 캐시에서 다시 나왔다 */
    private class CloudflareCachedFailure : RuntimeException("Cloudflare analytics is failing (retrying after a short pause)", null, false, false)

    private companion object {
        val FAILURE_TTL: java.time.Duration = java.time.Duration.ofSeconds(60)

        /** 시간 줄이 없는 지난 날을 직접 읽어 메우는 되돌아보기 — 요청 스레드에서 날마다 한 번씩 부르므로 최근 7일만(Cloudflare 는 한 달 전까지 답한다) */
        const val LIVE_LOOKBACK_DAYS = 7L

        /** 직접 읽은 지난 날(오늘 아님)의 캐시 수명 — 그날 숫자는 더 바뀌지 않는다. 실패는 [FAILURE_TTL] 그대로 */
        val PAST_DAY_TTL: java.time.Duration = java.time.Duration.ofHours(1)
    }
}
