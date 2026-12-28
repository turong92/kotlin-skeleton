package dev.sumin.skeleton.dashboard.cloudflare

import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.dashboard.DailySeries
import dev.sumin.skeleton.dashboard.DashboardCache
import dev.sumin.skeleton.dashboard.DashboardDailyRow
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 시간별 적재: UTC 시(`datetimeHour`)를 대시보드 시간대의 시로 옮겨 하루 칸을 0 까지 채워 적고, 지난 날의 시간 칸을 거기서 읽는다 */
class CloudflareIngestHourlyTest {
    private val api = FakeCloudflareApi()
    private val store = MemoryStore()
    private val properties = CloudflareProperties(accountId = "acc1", siteTag = "site1", apiToken = "tok-secret-1", baseUrl = api.baseUrl)
    private val day = LocalDate.parse("2026-10-26")
    private val seoul = ZoneId.of("Asia/Seoul")

    private fun source(zone: ZoneId, cache: DashboardCache = DashboardCache(Duration.ZERO)) =
        CloudflareSource(CloudflareAnalyticsClient(httpClient()), CloudflareSettings(properties, null), DailySeries({ store }, { zone }, { NOW }), cache, { zone })

    private fun metric(zone: ZoneId, cache: DashboardCache = DashboardCache(Duration.ZERO)) = CloudflareMetric("cloudflare.visits", "방문", 0, CloudflareKinds.VISITS, source(zone, cache))

    /** 적재 작업과 같은 길 — 적재기의 종류 목록으로 그날을 통째로 바꾼다 */
    private fun ingest(day: LocalDate, zone: ZoneId) = CloudflareIngestor(source(zone)).let { store.replace(day, CloudflareKinds.SOURCE, it.kinds, it.ingest(day, zone)) }

    @AfterTest
    fun close() = api.close()

    private fun scripted() {
        api.rows["total"] = listOf(FakeCloudflareApi.Row(count = 8, visits = 3))
        // 실측 모양: datetimeHour 는 UTC 시 — 서울 10-26 00시 = UTC 10-25 15시, 23시 = UTC 10-26 14시, 오늘(10-27) 10시 = UTC 01시
        api.rows["hour"] = listOf(
            FakeCloudflareApi.Row("2026-10-25T15:00:00Z", 5, 2), FakeCloudflareApi.Row("2026-10-26T14:00:00Z", 3, 1), FakeCloudflareApi.Row("2026-10-27T01:00:00Z", 6, 4),
        )
    }

    @Test
    fun `UTC hours land on the dashboard hour, every hour of the day is written even when zero, and loading again leaves the same rows`() {
        scripted()
        ingest(day, seoul)
        val first = store.rows.toMap()
        ingest(day, seoul)

        assertEquals(first, store.rows)
        fun value(kind: String, hour: String) = store.rows[listOf(day, "cloudflare", kind, hour)]!!.value
        assertEquals(2, value("visits_hour", "00"))
        assertEquals(5, value("pageviews_hour", "00"))
        assertEquals(1, value("visits_hour", "23"))
        assertEquals(0, value("visits_hour", "12"))   // 0 도 적는다 — 줄이 있으면 「그날은 시간별로 적재했다」
        assertEquals(48, store.rows.values.count { it.kind.endsWith("_hour") })
    }

    @Test
    fun `on the New York fall-back day the twice-run 01 hour is one row with both hours added`() {
        val newYork = ZoneId.of("America/New_York")
        val fallBack = LocalDate.parse("2026-11-01")
        // 01:00 EDT = 05:00Z, 01:00 EST = 06:00Z — 그날은 25시간
        api.rows["hour"] = listOf(FakeCloudflareApi.Row("2026-11-01T05:00:00Z", 4, 2), FakeCloudflareApi.Row("2026-11-01T06:00:00Z", 6, 3))
        ingest(fallBack, newYork)

        val request = api.requests.single()
        assertEquals(Instant.parse("2026-11-01T04:00:00Z"), Instant.parse(request.from))
        assertEquals(Instant.parse("2026-11-02T05:00:00Z"), Instant.parse(request.to))
        assertEquals(5, store.rows[listOf(fallBack, "cloudflare", "visits_hour", "01")]!!.value)
        assertEquals(24, store.rows.values.count { it.kind == "visits_hour" })
    }

    @Test
    fun `a zone that is not a whole number of hours from UTC turns the tiles hourly off and writes no hour rows`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        scripted()
        ingest(day, kolkata)

        assertTrue(store.rows.values.none { it.kind.endsWith("_hour") })
        assertFalse("hour" in api.requests.single().aliases)
        assertFalse(metric(kolkata).hourly)
        assertTrue(metric(seoul).hourly)
        assertTrue(metric(ZoneId.of("America/New_York")).hourly)
    }

    @Test
    fun `past hours are read from the hour rows, and an old day without hour rows is no history without asking Cloudflare`() {
        scripted()
        ingest(day, seoul)
        val oneDay = DashboardRange(Instant.parse("2026-10-25T15:00:00Z"), Instant.parse("2026-10-26T15:00:00Z"), seoul)

        val points = metric(seoul).series(oneDay, DashboardInterval.HOUR)
        assertEquals(DashboardResult.Status.OK, points.status)
        assertEquals(24, points.data!!.size)
        assertEquals(2, points.data!!.first().value)
        assertEquals(1, points.data!!.last().value)

        // 09-20 은 일별 줄만 있고(시간별 적재 전) 직접 메우는 최근 7일보다 오래됐다 — 0 으로 채우지 않고 NO_HISTORY
        store.upsert(listOf(DashboardDailyRow(LocalDate.parse("2026-09-20"), "cloudflare", "visits", "", 9)))
        api.requests.clear()
        val old = DashboardRange(Instant.parse("2026-09-19T15:00:00Z"), Instant.parse("2026-09-20T15:00:00Z"), seoul)
        assertEquals(DashboardResult.Status.NO_HISTORY, metric(seoul).series(old, DashboardInterval.HOUR).status)
        assertEquals(0, api.requests.size)
        assertEquals(DashboardResult.Status.OK, metric(seoul).series(old, DashboardInterval.DAY).status)
    }

    @Test
    fun `a recent day not loaded yet (yesterday before the nightly load) is read live for that whole day`() {
        scripted()
        (20..25).forEach { ingest(LocalDate.parse("2026-10-$it"), seoul) }
        api.requests.clear()
        val week = DashboardRange(Instant.parse("2026-10-20T15:00:00Z"), NOW, seoul)   // 10-21 ~ 오늘, 어제(10-26)는 아직 적재 전

        val points = metric(seoul).series(week, DashboardInterval.HOUR)
        assertEquals(DashboardResult.Status.OK, points.status)
        fun at(utc: String) = points.data!!.single { it.at == Instant.parse(utc) }.value
        assertEquals(2, at("2026-10-25T15:00:00Z"))   // 어제 00시 — 직접
        assertEquals(1, at("2026-10-26T14:00:00Z"))   // 어제 23시 — 직접
        assertEquals(4, at("2026-10-27T01:00:00Z"))   // 오늘 10시
        // 어제도 오늘도 하루 전체를 묻는다(캐시 키가 날마다 하나)
        assertEquals(
            listOf("2026-10-25T15:00:00Z" to "2026-10-26T15:00:00Z", "2026-10-26T15:00:00Z" to "2026-10-27T15:00:00Z").map { Instant.parse(it.first) to Instant.parse(it.second) },
            api.requests.map { Instant.parse(it.from) to Instant.parse(it.to) },
        )
    }

    @Test
    fun `an empty day eight days back is no history without asking Cloudflare, and an empty yesterday read live stays cached past the live-cache`() {
        scripted()
        val eightDaysBack = DashboardRange(Instant.parse("2026-10-18T15:00:00Z"), Instant.parse("2026-10-19T15:00:00Z"), seoul)   // 10-19
        assertEquals(DashboardResult.Status.NO_HISTORY, metric(seoul).series(eightDaysBack, DashboardInterval.HOUR).status)
        assertEquals(0, api.requests.size)

        var nanos = 0L
        val cached = metric(seoul, DashboardCache(Duration.ofMinutes(5), nanoTime = { nanos }))
        val yesterday = DashboardRange(Instant.parse("2026-10-25T15:00:00Z"), Instant.parse("2026-10-26T15:00:00Z"), seoul)
        assertEquals(DashboardResult.Status.OK, cached.series(yesterday, DashboardInterval.HOUR).status)
        nanos += Duration.ofMinutes(6).toNanos()   // live-cache(5분)는 지났다 — 지난 날은 바뀌지 않으니 더 길게 담는다
        assertEquals(DashboardResult.Status.OK, cached.series(yesterday, DashboardInterval.HOUR).status)
        assertEquals(1, api.requests.size)
    }

    @Test
    fun `today's hours are asked once per cache period even when the range end moves with now, and a failure is asked once too`() {
        scripted()
        val start = Instant.parse("2026-10-26T15:00:00Z")   // 서울 오늘 00시
        val cached = metric(seoul, DashboardCache(Duration.ofMinutes(5)))
        assertEquals(DashboardResult.Status.OK, cached.series(DashboardRange(start, NOW, seoul), DashboardInterval.HOUR).status)
        assertEquals(DashboardResult.Status.OK, cached.series(DashboardRange(start, NOW.plusSeconds(75), seoul), DashboardInterval.HOUR).status)
        assertEquals(1, api.requests.size)

        api.status = 500
        api.requests.clear()
        val failing = metric(seoul, DashboardCache(Duration.ofMinutes(5)))
        assertEquals(DashboardResult.Status.ERROR, failing.series(DashboardRange(start, NOW, seoul), DashboardInterval.HOUR).status)
        assertEquals(DashboardResult.Status.ERROR, failing.series(DashboardRange(start, NOW.plusSeconds(75), seoul), DashboardInterval.HOUR).status)
        assertEquals(1, api.requests.size)
    }
}
