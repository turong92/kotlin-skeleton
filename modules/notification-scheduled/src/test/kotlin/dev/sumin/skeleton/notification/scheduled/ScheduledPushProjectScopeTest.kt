package dev.sumin.skeleton.notification.scheduled

import dev.sumin.skeleton.common.project.ProjectConfigKeys
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.notification.advertising.AdvertisingConsent
import dev.sumin.skeleton.notification.advertising.AdvertisingConsentPolicy
import dev.sumin.skeleton.notification.advertising.AdvertisingGate
import dev.sumin.skeleton.notification.advertising.AdvertisingGates
import dev.sumin.skeleton.notification.advertising.AdvertisingProperties
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.mock.env.MockEnvironment

/** 예약 광고 푸시도 프로젝트가 적은 광고 설정(꼬리 문구 · 야간 시각)으로 돈다 */
class ScheduledPushProjectScopeTest {
    private val now = Instant.parse("2026-11-02T03:00:00Z")   // 12:00 KST
    private val clock = TimeProvider { now }
    private val policy = AdvertisingConsentPolicy { _, _ -> AdvertisingConsent(send = true, night = false) }

    private val registry: ProjectRegistry = MockEnvironment().apply {
        setProperty("skeleton.project-routing.mode", "path")
        setProperty("skeleton.projects.app-a.schema", "app_a")
        setProperty("skeleton.notification.advertising.sender-name", "Example Co.")
        setProperty("skeleton.projects.app-a.config.notification.advertising.types[0]", "reminder.ad")
        setProperty("skeleton.projects.app-a.config.notification.advertising.fallback-zone", "Asia/Seoul")
        setProperty("skeleton.projects.app-a.config.notification.advertising.body-suffix", "app-a opt out")
        setProperty("skeleton.projects.app-a.config.notification.advertising.night-start", "11:00")
        setProperty("skeleton.projects.app-a.config.notification.advertising.night-end", "13:00")
    }.let { ProjectRegistry.from(it, ProjectConfigKeys.SUPPORTED) }

    private val global = AdvertisingGate(
        AdvertisingProperties(types = listOf("reminder.ad"), fallbackZone = "Asia/Seoul", senderName = "Example Co.", bodySuffix = "common opt out"),
        policy, null, clock,
    )
    private val gates = AdvertisingGates(global, registry, policy, null, clock)
    private val store = FakeScheduledPushStore()
    private val publisher = RecordingPublisher()
    private val properties = ScheduledPushProperties(enabled = true, type = "reminder", advertisingType = "reminder.ad")
    private val sweep = ScheduledPushSweep(store, publisher, { gates.current() }, properties, clock)

    @Test
    fun `inside a project the sweep brands with the project's own suffix and holds in the project's night`() {
        ScheduledPushes(store, properties, clock).schedule(ScheduledPush("k1", "acc_1", now, "제목", "본문", null, true))
        ProjectContext.runIn(registry.byId("app-a")!!) { sweep.run() }
        // 프로젝트 야간(11~13시)이라 광고는 보내지 않고 미룬다 - 공통 게이트(야간 21~08시)로 읽으면 바로 나가 버린다
        assertEquals(0, publisher.events.size)
        assertTrue(store.rows.getValue("k1").push.runAt.isAfter(now))
    }

    @Test
    fun `outside any project the sweep keeps using the common gate exactly as before`() {
        ScheduledPushes(store, properties, clock).schedule(ScheduledPush("k1", "acc_1", now, "제목", "본문", null, true))
        sweep.run()
        assertEquals("본문\ncommon opt out", publisher.events.single().message)
    }
}
