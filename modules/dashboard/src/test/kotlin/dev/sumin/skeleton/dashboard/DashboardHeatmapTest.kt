package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardAmount
import dev.sumin.skeleton.common.dashboard.DashboardBuckets
import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardMetric
import dev.sumin.skeleton.common.dashboard.DashboardPoint
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.common.dashboard.DashboardUnit
import dev.sumin.skeleton.dashboardtest.DashboardTestApplication
import dev.sumin.skeleton.dashboardtest.operator
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/** 사건 시각을 한 번 읽어 칸에 나누는 기여(DB 기여와 같은 꼴). 범위 밖 사건은 [DashboardBuckets] 가 버린다 — 잘린 범위가 오면 미래 사건은 안 센다 */
class EventsMetric(
    override val key: String,
    private val events: List<Instant> = emptyList(),
    override val unit: DashboardUnit = DashboardUnit.COUNT,
    override val hourly: Boolean = true,
    private val fail: Boolean = false,
) : DashboardMetric {
    override val label = key
    override val source = "db"
    override val order = 0
    val ranges = CopyOnWriteArrayList<DashboardRange>()

    override fun value(range: DashboardRange) = DashboardResult(DashboardResult.Status.OK, listOf(DashboardAmount(events.size.toLong())))

    override fun series(range: DashboardRange, interval: DashboardInterval, currency: String?): DashboardResult<List<DashboardPoint>> {
        if (fail) throw IllegalStateException("token=secret-value")
        ranges += range
        return DashboardResult(DashboardResult.Status.OK, DashboardBuckets.series(range, interval, events.map { it to 1 }) { it.size.toLong() })
    }
}

/** 요일 × 시 칸 — 대시보드 시간대의 요일 · 시로 접는다(행 0 = 월요일), `hours` 는 그 칸에 든 시간 칸 수 */
class DashboardHeatmapFoldTest {
    private val seoul = ZoneId.of("Asia/Seoul")
    private val newYork = ZoneId.of("America/New_York")
    private val farFuture = Instant.parse("2030-01-01T00:00:00Z")

    private fun heatmap(metric: DashboardMetric, zone: ZoneId, from: String, to: String, now: Instant = farFuture) =
        DashboardAssembler(
            metrics = { listOf(metric) },
            rankings = { emptyList() },
            funnel = { null },
            cache = DashboardCache(Duration.ZERO),
            currency = { "KRW" },
            now = { now },
        ).heatmap(metric.key, DashboardRangeParser(zone) { now }.parse(from, to))

    @Test
    fun `a Monday 09 o'clock event lands in row 0 column 9, and the day starts at local midnight not UTC`() {
        val metric = EventsMetric(
            "h.events",
            listOf(
                Instant.parse("2026-10-26T00:15:00Z"), // 월 09:15 KST
                Instant.parse("2026-10-25T15:30:00Z"), // 월 00:30 KST (UTC 로는 일요일 15시)
            ),
        )
        val grid = heatmap(metric, seoul, "2026-10-26", "2026-10-26")
        assertEquals("OK", grid.status.name)
        assertEquals("Asia/Seoul", grid.zone)
        assertEquals("h.events", grid.metric)
        assertEquals(1L, grid.totals[0][9])
        assertEquals(1L, grid.totals[0][0])
        assertEquals(0L, grid.totals[6][15])
        assertEquals(List(24) { 1 }, grid.hours[0])
        assertEquals(List(24) { 0 }, grid.hours[6])
    }

    @Test
    fun `New York spring forward leaves 02 with no hour and fall back counts 01 twice`() {
        val spring = heatmap(EventsMetric("h.events"), newYork, "2026-03-08", "2026-03-08") // 3월 둘째 일요일
        assertEquals(0, spring.hours[6][2])
        assertEquals(1, spring.hours[6][3])
        assertEquals(23, spring.hours[6].sum())
        val fall = heatmap(EventsMetric("h.events"), newYork, "2026-11-01", "2026-11-01") // 11월 첫째 일요일
        assertEquals(2, fall.hours[6][1])
        assertEquals(25, fall.hours[6].sum())
    }

    @Test
    fun `hours after now are not counted, and an event already stamped in the future is dropped`() {
        val now = Instant.parse("2026-10-28T05:30:00Z") // 수 14:30 KST
        val metric = EventsMetric("h.events", listOf(Instant.parse("2026-10-28T11:00:00Z"))) // 수 20:00 KST
        val grid = heatmap(metric, seoul, "2026-10-26", "2026-11-01", now)
        assertEquals(now, metric.ranges.single().to)
        assertEquals(1, grid.hours[2][14])
        assertEquals(0, grid.hours[2][15])
        assertEquals(0L, grid.totals[2][20])
        assertEquals(0, grid.hours[3].sum())
        assertEquals(24, grid.hours[1].sum())
    }

    @Test
    fun `a range that has not started yet asks nothing and has no hours`() {
        val metric = EventsMetric("h.events")
        val grid = heatmap(metric, seoul, "2026-11-02", "2026-11-08", Instant.parse("2026-10-28T05:30:00Z"))
        assertEquals("OK", grid.status.name)
        assertTrue(metric.ranges.isEmpty())
        assertEquals(0, grid.hours.sumOf { it.sum() })
    }

    @Test
    fun `in a 10 day range the weekdays seen twice hold 48 hours and the others 24`() {
        val grid = heatmap(EventsMetric("h.events"), seoul, "2026-10-26", "2026-11-04") // 월 ~ 다음 주 수
        assertEquals(listOf(48, 48, 48, 24, 24, 24, 24), grid.hours.map { it.sum() })
    }

    @Test
    fun `a failing contributor gives ERROR with empty cells`() {
        val grid = heatmap(EventsMetric("h.events", fail = true), seoul, "2026-10-26", "2026-10-26")
        assertEquals("ERROR", grid.status.name)
        assertEquals(7, grid.totals.size)
        assertEquals(0, grid.hours.sumOf { it.sum() })
    }

    @Test
    fun `a money tile that says hourly stops the app at startup`() {
        val failure = assertFailsWith<Exception> {
            SpringApplicationBuilder(DashboardTestApplication::class.java, HourlyMoneyFakes::class.java)
                .web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off")
                .run()
                .close()
        }
        assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { "h.money" in it.message.orEmpty() }, failure.toString())
    }
}

@TestConfiguration(proxyBeanMethods = false)
class HourlyMoneyFakes {
    @Bean fun hourlyMoney() = EventsMetric("h.money", unit = DashboardUnit.MONEY)
}

@TestConfiguration(proxyBeanMethods = false)
class HeatmapFakes {
    @Bean fun heatEvents() = EventsMetric("h.events", listOf(Instant.parse("2026-10-26T00:15:00Z")))

    @Bean fun heatPlain() = EventsMetric("h.plain", hourly = false)
}

private const val HEATMAP = "/api/v1/admin/dashboard/heatmap"
private const val RANGE = "from=2026-10-26&to=2026-10-26"

/** 경로: `dashboard.read` 없으면 403, 익명 401, 모르는 키와 시간별이 아닌 타일은 404 `DASHBOARD.HEATMAP_NOT_FOUND` */
@SpringBootTest(
    classes = [DashboardTestApplication::class],
    properties = ["skeleton.dashboard.admin.enabled=true", "skeleton.dashboard.zone=Asia/Seoul", "skeleton.authz.roles.VIEWER=dashboard.read"],
)
@AutoConfigureMockMvc
@Import(HeatmapFakes::class)
class DashboardHeatmapAccessTest {
    @Autowired lateinit var mvc: MockMvc

    private val viewer = operator("acc_viewer", "VIEWER")
    private val other = operator("acc_other", "USER")

    @Test
    fun `anonymous is 401 and an operator without dashboard read is 403, even for an unknown key`() {
        listOf("$HEATMAP/h.events?$RANGE", "$HEATMAP/nope?$RANGE").forEach { path ->
            mvc.perform(get(path)).andExpect(status().isUnauthorized)
            mvc.perform(get(path).principal(other)).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("COMMON.FORBIDDEN"))
        }
    }

    @Test
    fun `an unknown key and a tile that is not hourly are 404`() {
        listOf("nope", "h.plain").forEach { key ->
            mvc.perform(get("$HEATMAP/$key?$RANGE").principal(viewer))
                .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("DASHBOARD.HEATMAP_NOT_FOUND"))
        }
    }

    @Test
    fun `dashboard read gets a 7 by 24 grid in the dashboard zone`() {
        mvc.perform(get("$HEATMAP/h.events?$RANGE").principal(viewer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.value.metric").value("h.events"))
            .andExpect(jsonPath("$.value.zone").value("Asia/Seoul"))
            .andExpect(jsonPath("$.value.status").value("OK"))
            .andExpect(jsonPath("$.value.freshness.kind").value("LIVE"))
            .andExpect(jsonPath("$.value.totals.length()").value(7))
            .andExpect(jsonPath("$.value.totals[0].length()").value(24))
            .andExpect(jsonPath("$.value.totals[0][9]").value(1))
            .andExpect(jsonPath("$.value.hours[0][9]").value(1))
            .andExpect(jsonPath("$.value.hours[1][9]").value(0))
    }

    @Test
    fun `the overview says which tiles are hourly`() {
        mvc.perform(get("/api/v1/admin/dashboard?$RANGE").principal(viewer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.value.metrics[?(@.key == 'h.events')].hourly").value(true))
            .andExpect(jsonPath("$.value.metrics[?(@.key == 'h.plain')].hourly").value(false))
    }
}
