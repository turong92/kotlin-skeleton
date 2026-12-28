package dev.sumin.skeleton.dashboard.cloudflare

import dev.sumin.skeleton.dashboard.DashboardDailyRow
import dev.sumin.skeleton.dashboard.DashboardIngestor
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 하루치를 일별 표 행으로: 전체 방문 · 페이지뷰(차원 빈 문자열) + 유입 · 경로 · 국가 · 기기 상위. 경로는 쿼리 문자열과 조각을 뗀다 (개인을 알아볼 수 있는 값이 표에 남지 않게). 값은 Cloudflare 가 돌려준 추정값 그대로다(표본 간격을 다시 곱하지 않는다).
 * 같은 날을 다시 적재하면 같은 행이다 (저장소가 덮어쓴다). 연결 정보가 비면 아무것도 하지 않는다.
 */
class CloudflareIngestor(private val data: CloudflareSource) : DashboardIngestor {
    override val source = CloudflareKinds.SOURCE
    override val kinds = setOf(
        CloudflareKinds.VISITS, CloudflareKinds.PAGEVIEWS, CloudflareKinds.REFERRER, CloudflareKinds.PATH, CloudflareKinds.COUNTRY, CloudflareKinds.DEVICE,
        CloudflareKinds.VISITS_HOUR, CloudflareKinds.PAGEVIEWS_HOUR,
    )

    override fun active() = data.connected()

    override fun ingest(day: LocalDate, zone: ZoneId): List<DashboardDailyRow> {
        if (!data.connected()) return emptyList()
        val hourly = CloudflareKinds.wholeHours(zone)
        val loaded = data.day(day, zone, hourly)
        val total = loaded[CloudflareAnalyticsClient.Grouping.TOTAL].orEmpty()
        val rows = ArrayList<DashboardDailyRow>()
        rows += row(day, CloudflareKinds.VISITS, "", total.sumOf { it.visits })
        rows += row(day, CloudflareKinds.PAGEVIEWS, "", total.sumOf { it.pageviews })
        if (hourly) rows += hours(day, zone, loaded[CloudflareAnalyticsClient.Grouping.HOUR].orEmpty())
        rows += dimensional(day, CloudflareKinds.REFERRER, loaded[CloudflareAnalyticsClient.Grouping.REFERRER].orEmpty())
        rows += dimensional(day, CloudflareKinds.PATH, loaded[CloudflareAnalyticsClient.Grouping.PATH].orEmpty())
        rows += dimensional(day, CloudflareKinds.COUNTRY, loaded[CloudflareAnalyticsClient.Grouping.COUNTRY].orEmpty())
        rows += dimensional(day, CloudflareKinds.DEVICE, loaded[CloudflareAnalyticsClient.Grouping.DEVICE].orEmpty())
        return rows
    }

    /** 값이 0 인 줄(자기 사이트 안의 이동 …)은 넣지 않는다. 같은 차원으로 모이는 줄(쿼리만 다른 경로)은 더한다 */
    private fun dimensional(day: LocalDate, kind: String, rows: List<CloudflareRow>): List<DashboardDailyRow> {
        val sums = LinkedHashMap<String, Long>()
        rows.forEach { row -> CloudflareKinds.value(kind, row).takeIf { it > 0 }?.let { sums.merge(CloudflareKinds.dimension(kind, row.dimension).take(MAX_DIMENSION), it, Long::plus) } }
        return sums.map { (dimension, n) -> row(day, kind, dimension, n) }
    }

    /**
     * 시간별 방문 · 페이지뷰: `datetimeHour`(UTC 시)를 대시보드 시간대의 시 `00` ~ `23` 으로 옮긴다. 그날 있는 시는 0 이어도 모두 적는다 — 줄이 있으면 「그날은 시간별로 적재했다」는 표시다
     * (적재 전 날을 0 으로 보이지 않게). 여름시간제로 겹친 시(두 번 있는 01시)는 한 줄로 더하고, 빠진 시는 줄이 없다
     */
    private fun hours(day: LocalDate, zone: ZoneId, rows: List<CloudflareRow>): List<DashboardDailyRow> {
        val from = day.atStartOfDay(zone).toInstant()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant()
        fun label(at: Instant) = "%02d".format(at.atZone(zone).hour)
        val visits = sortedMapOf<String, Long>()
        val pageviews = sortedMapOf<String, Long>()
        generateSequence(from) { it.plus(Duration.ofHours(1)) }.takeWhile { it.isBefore(to) }.forEach { visits[label(it)] = 0; pageviews[label(it)] = 0 }
        rows.forEach { row ->
            val at = Instant.parse(row.dimension)
            if (at.isBefore(from) || !at.isBefore(to)) return@forEach
            visits.merge(label(at), row.visits, Long::plus)
            pageviews.merge(label(at), row.pageviews, Long::plus)
        }
        return visits.map { (hour, n) -> row(day, CloudflareKinds.VISITS_HOUR, hour, n) } + pageviews.map { (hour, n) -> row(day, CloudflareKinds.PAGEVIEWS_HOUR, hour, n) }
    }

    private fun row(day: LocalDate, kind: String, dimension: String, value: Long) = DashboardDailyRow(day, CloudflareKinds.SOURCE, kind, dimension, value)

    private companion object {
        const val MAX_DIMENSION = 200
    }
}
