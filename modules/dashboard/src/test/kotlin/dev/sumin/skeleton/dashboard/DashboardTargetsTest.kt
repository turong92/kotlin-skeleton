package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardAmount
import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardUnit
import dev.sumin.skeleton.dashboardtest.DashboardTestApplication
import dev.sumin.skeleton.dashboardtest.FakeMetric
import dev.sumin.skeleton.dashboardtest.ok
import dev.sumin.skeleton.dashboardtest.operator
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

private const val TARGETS = "/api/v1/admin/dashboard/targets"
private const val OVERVIEW = "/api/v1/admin/dashboard"
private const val WEEK = "from=2026-10-20&to=2026-10-26"

/** 기간 목표 = 하루 목표 × 기간 일수, 칸 목표 = 하루 목표 × 칸의 날짜 수 */
class DashboardTargetsPeriodTest {
    private val parser = DashboardRangeParser(ZoneId.of("Asia/Seoul")) { Instant.parse("2026-12-01T00:00:00Z") }
    private fun target(perDay: Long, currency: String? = null) = DashboardTarget("t.count", perDay, currency, "acc_admin", Instant.EPOCH)

    @Test
    fun `seven days times 100 a day is 700, one point per day of 100`() {
        val result = DashboardTargets.periodTarget(target(100), parser.parse("2026-10-20", "2026-10-26"), null)!!

        assertEquals(DashboardAmount(700), result.value)
        assertEquals(List(7) { 100L }, result.series!!.map { it.value })
    }

    @Test
    fun `the cut last week of a 30 day range counts its two days`() {
        val period = parser.parse("2026-10-01", "2026-10-30").copy(interval = DashboardInterval.WEEK)
        val result = DashboardTargets.periodTarget(target(100), period, null)!!

        assertEquals(3000, result.value.amount)
        assertEquals(listOf(700L, 700L, 700L, 700L, 200L), result.series!!.map { it.value })
    }

    @Test
    fun `a one day range has the day target and no series`() {
        val result = DashboardTargets.periodTarget(target(100), parser.parse("2026-10-20", "2026-10-20"), null)!!

        assertEquals(100, result.value.amount)
        assertNull(result.series)
    }

    @Test
    fun `a money target in another currency than the tile has no target`() {
        assertNull(DashboardTargets.periodTarget(target(100, "USD"), parser.parse("2026-10-20", "2026-10-26"), "KRW"))
        assertEquals(DashboardAmount(700, "KRW"), DashboardTargets.periodTarget(target(100, "KRW"), parser.parse("2026-10-20", "2026-10-26"), "KRW")!!.value)
    }
}

@TestConfiguration(proxyBeanMethods = false)
class MemoryTargetStore {
    @Bean fun targetStore(): DashboardTargetStore = object : DashboardTargetStore {
        private val rows = ConcurrentHashMap<String, DashboardTarget>()
        override fun all() = rows.values.sortedBy { it.metricKey }
        override fun save(target: DashboardTarget) { rows[target.metricKey] = target }
        override fun delete(metricKey: String) { rows.remove(metricKey) }
    }
}

@TestConfiguration(proxyBeanMethods = false)
class TargetFakes {
    @Bean fun targetCount() = FakeMetric("t.count", order = 1, additive = true) { ok(DashboardAmount(7)) }

    @Bean fun targetMoney() = FakeMetric("t.money", order = 2, unit = DashboardUnit.MONEY, additive = true) { ok(DashboardAmount(900, "KRW")) }

    @Bean fun targetActive() = FakeMetric("t.active", order = 3) { ok(DashboardAmount(3)) }
}

/** 목표 API: 넣기 · 덮기 · 지우기, 검증 400, 권한(읽기 / 관리), 개요의 `target` · `canSetTarget` */
@SpringBootTest(
    classes = [DashboardTestApplication::class],
    properties = [
        "skeleton.dashboard.admin.enabled=true", "skeleton.dashboard.currency=KRW",
        "skeleton.authz.roles.VIEWER=dashboard.read", "skeleton.authz.roles.MANAGER=dashboard.read,dashboard.manage",
    ],
)
@AutoConfigureMockMvc
@Import(TargetFakes::class, MemoryTargetStore::class)
class DashboardTargetsTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var store: DashboardTargetStore

    private val viewer = operator("acc_viewer", "VIEWER")
    private val manager = operator("acc_manager", "MANAGER")

    @BeforeEach
    fun clean() = store.all().forEach { store.delete(it.metricKey) }

    private fun putTarget(key: String, body: String, who: org.springframework.security.authentication.TestingAuthenticationToken = manager) =
        mvc.perform(put("$TARGETS/$key").principal(who).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `a saved target shows on its tile as day target times days, and only additive tiles can take one`() {
        putTarget("t.count", """{"perDay":100}""").andExpect(status().isOk).andExpect(jsonPath("$.value.metricKey").value("t.count"))
        putTarget("t.money", """{"perDay":5000,"currency":"KRW"}""").andExpect(status().isOk)

        mvc.perform(get("$OVERVIEW?$WEEK").principal(viewer)).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.metrics[0].key").value("t.count"))
            .andExpect(jsonPath("$.value.metrics[0].canSetTarget").value(true))
            .andExpect(jsonPath("$.value.metrics[0].target.perDay").value(100))
            .andExpect(jsonPath("$.value.metrics[0].target.value.amount").value(700))
            .andExpect(jsonPath("$.value.metrics[0].target.series.length()").value(7))
            .andExpect(jsonPath("$.value.metrics[1].target.value.amount").value(35000))
            .andExpect(jsonPath("$.value.metrics[1].target.value.currency").value("KRW"))
            .andExpect(jsonPath("$.value.metrics[2].canSetTarget").value(false))
            .andExpect(jsonPath("$.value.metrics[2].target").isEmpty)
        mvc.perform(get(TARGETS).principal(viewer)).andExpect(status().isOk)
            .andExpect(jsonPath("$.values.length()").value(2)).andExpect(jsonPath("$.values[0].updatedBy").value("acc_manager"))
    }

    @Test
    fun `overwriting and deleting change the overview at once`() {
        putTarget("t.count", """{"perDay":100}""").andExpect(status().isOk)
        mvc.perform(get("$OVERVIEW?$WEEK").principal(viewer)).andExpect(jsonPath("$.value.metrics[0].target.value.amount").value(700))

        putTarget("t.count", """{"perDay":200}""").andExpect(status().isOk)
        mvc.perform(get("$OVERVIEW?$WEEK").principal(viewer)).andExpect(jsonPath("$.value.metrics[0].target.value.amount").value(1400))

        mvc.perform(delete("$TARGETS/t.count").principal(manager)).andExpect(status().isNoContent)
        mvc.perform(get("$OVERVIEW?$WEEK").principal(viewer)).andExpect(jsonPath("$.value.metrics[0].target").isEmpty)
    }

    @Test
    fun `unknown tile, non additive tile, money without currency, currency on a count, zero or less and overflow are 400 TARGET_INVALID`() {
        listOf(
            "no.such" to """{"perDay":100}""",
            "t.active" to """{"perDay":100}""",
            "t.money" to """{"perDay":100}""",
            "t.count" to """{"perDay":100,"currency":"KRW"}""",
            "t.count" to """{"perDay":0}""",
            "t.count" to """{"perDay":-5}""",
            "t.count" to """{"perDay":${Long.MAX_VALUE / 366 + 1}}""",
            "t.count" to """{}""",
        ).forEach { (key, body) ->
            putTarget(key, body).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("DASHBOARD.TARGET_INVALID"))
        }
        assertEquals(emptyList(), store.all())
    }

    @Test
    fun `dashboard read alone cannot save or delete, anonymous is 401`() {
        putTarget("t.count", """{"perDay":100}""", viewer).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("COMMON.FORBIDDEN"))
        mvc.perform(delete("$TARGETS/t.count").principal(viewer)).andExpect(status().isForbidden)
        mvc.perform(get(TARGETS)).andExpect(status().isUnauthorized)
        mvc.perform(put("$TARGETS/t.count").contentType(MediaType.APPLICATION_JSON).content("""{"perDay":100}""")).andExpect(status().isUnauthorized)
        mvc.perform(delete("$TARGETS/t.count")).andExpect(status().isUnauthorized)
        mvc.perform(get(TARGETS).principal(operator("acc_other", "USER"))).andExpect(status().isForbidden)
    }
}

/** 저장소(dashboard-jdbc)가 없으면 셋 다 404 TARGETS_UNAVAILABLE 이고 타일에 목표도 「목표」 단추(canSetTarget)도 없다 */
@SpringBootTest(
    classes = [DashboardTestApplication::class],
    properties = ["skeleton.dashboard.admin.enabled=true", "skeleton.authz.roles.MANAGER=dashboard.read,dashboard.manage"],
)
@AutoConfigureMockMvc
@Import(TargetFakes::class)
class DashboardTargetsUnavailableTest {
    @Autowired lateinit var mvc: MockMvc

    private val manager = operator("acc_manager", "MANAGER")

    @Test
    fun `no store is 404 with its own code on every target path`() {
        listOf(
            get(TARGETS).principal(manager),
            put("$TARGETS/t.count").principal(manager).contentType(MediaType.APPLICATION_JSON).content("""{"perDay":100}"""),
            delete("$TARGETS/t.count").principal(manager),
        ).forEach { mvc.perform(it).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("DASHBOARD.TARGETS_UNAVAILABLE")) }
        mvc.perform(get("$OVERVIEW?$WEEK").principal(manager)).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.metrics[0].canSetTarget").value(false)).andExpect(jsonPath("$.value.metrics[0].target").isEmpty)
    }
}
