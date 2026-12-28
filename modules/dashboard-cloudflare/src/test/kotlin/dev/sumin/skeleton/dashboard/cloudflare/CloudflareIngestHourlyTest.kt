package dev.sumin.skeleton.dashboard.cloudflare

import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.dashboard.DailySeries
import dev.sumin.skeleton.dashboard.DashboardCache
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

    private fun source(zone: ZoneId) =
        CloudflareSource(CloudflareAnalyticsClient(httpClient()), CloudflareSettings(properties, null), DailySeries({ store }, { zone }, { NOW }), DashboardCache(Duration.ZERO), { zone })

    private fun metric(zone: ZoneId) = CloudflareMetric("cloudflare.visits", "방문", 0, CloudflareKinds.VISITS, source(zone))

    @AfterTest
    fun close() = api.close()

    private fun scripted() {
        api.rows["total"] = listOf(FakeCloudflareApi.Row(count = 8, visits = 3))
        // 실측 모양: datetimeHour 는 UTC 시 — 서울 10-26 00시 = UTC 10-25 15시, 23시 = UTC 10-26 14시
        api.rows["hour"] = listOf(FakeCloudflareApi.Row("2026-10-25T15:00:00Z", 5, 2), FakeCloudflareApi.Row("2026-10-26T14:00:00Z", 3, 1))
    }

    @Test
    fun `UTC hours land on the dashboard hour, every hour of the day is written even when zero, and loading again leaves the same rows`() {
        val seoul = ZoneId.of("Asia/Seoul")
        scripted()
        store.upsert(CloudflareIngestor(source(seoul)).ingest(day, seoul))
        val first = store.rows.toMap()
        store.upsert(CloudflareIngestor(source(seoul)).ingest(day, seoul))

        assertEquals(first, store.rows)
        fun value(kind: String, hour: String) = store.rows[listOf(day, "cloudflare", kind, hour)]!!.value
        assertEquals(2, value("visits_hour", "00"))
        assertEquals(5, value("pageviews_hour", "00"))
        assertEquals(1, value("visits_hour", "23"))
        assertEquals(0, value("visits_hour", "12"))   // 0 도 적는다 — 줄이 있으면 「그날은 시간별로 적재했다」
        assertEquals(48, store.rows.values.count { it.kind.endsWith("_hour") })
    }

    @Test
    fun `a zone that is not a whole number of hours from UTC turns the tiles hourly off and writes no hour rows`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        scripted()
        store.upsert(CloudflareIngestor(source(kolkata)).ingest(day, kolkata))

        assertTrue(store.rows.values.none { it.kind.endsWith("_hour") })
        assertFalse("hour" in api.requests.single().aliases)
        assertFalse(metric(kolkata).hourly)
        assertTrue(metric(ZoneId.of("Asia/Seoul")).hourly)
        assertTrue(metric(ZoneId.of("America/New_York")).hourly)
    }

    @Test
    fun `past hours are read from the hour rows, and a past day loaded before hourly loading existed is no history`() {
        val seoul = ZoneId.of("Asia/Seoul")
        scripted()
        store.upsert(CloudflareIngestor(source(seoul)).ingest(day, seoul))
        val oneDay = DashboardRange(Instant.parse("2026-10-25T15:00:00Z"), Instant.parse("2026-10-26T15:00:00Z"), seoul)

        val points = metric(seoul).series(oneDay, DashboardInterval.HOUR)
        assertEquals(DashboardResult.Status.OK, points.status)
        assertEquals(24, points.data!!.size)
        assertEquals(2, points.data!!.first().value)
        assertEquals(1, points.data!!.last().value)

        // 10-25 는 일별 줄만 있다(시간별 적재 전) — 0 으로 채우지 않고 NO_HISTORY
        store.upsert(listOf(dev.sumin.skeleton.dashboard.DashboardDailyRow(LocalDate.parse("2026-10-25"), "cloudflare", "visits", "", 9)))
        val twoDays = DashboardRange(Instant.parse("2026-10-24T15:00:00Z"), Instant.parse("2026-10-26T15:00:00Z"), seoul)
        assertEquals(DashboardResult.Status.NO_HISTORY, metric(seoul).series(twoDays, DashboardInterval.HOUR).status)
        assertEquals(DashboardResult.Status.OK, metric(seoul).series(twoDays, DashboardInterval.DAY).status)
    }
}
