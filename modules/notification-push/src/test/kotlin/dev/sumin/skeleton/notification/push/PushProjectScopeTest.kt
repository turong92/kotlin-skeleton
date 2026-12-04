package dev.sumin.skeleton.notification.push

import dev.sumin.skeleton.common.project.ProjectConfigKeys
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.notification.InMemoryNotificationBroker
import dev.sumin.skeleton.notification.InMemoryNotificationInboxRepository
import dev.sumin.skeleton.notification.InMemoryNotificationMuteRepository
import dev.sumin.skeleton.notification.NotificationEvent
import dev.sumin.skeleton.notification.advertising.AdvertisingConsent
import dev.sumin.skeleton.notification.advertising.AdvertisingGate
import dev.sumin.skeleton.notification.advertising.AdvertisingGates
import dev.sumin.skeleton.notification.advertising.AdvertisingProperties
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.springframework.mock.env.MockEnvironment

/** 프로젝트가 자기 푸시 종류 · 광고 종류를 적으면 실제 푸시 발송(채널)이 그 값으로 돈다 - 프로젝트에서만 광고인 종류도 야간에는 보류된다 */
class PushProjectScopeTest {
    private val night = Instant.parse("2026-10-31T14:30:00Z")     // 서울 23:30
    private val clock = MutableTime(night)
    private val broker = InMemoryNotificationBroker(InMemoryNotificationInboxRepository(), muteRepository = InMemoryNotificationMuteRepository())
    private val devices = FakePushDeviceStore()
    private val tasks = RecordingPushTasks()
    private val policy = FakeAdvertisingPolicy(mapOf("acc_ok" to AdvertisingConsent(send = true, night = false)))
    private val properties = PushProperties(enabled = true, types = listOf("common.type"))

    private val registry: ProjectRegistry = MockEnvironment().apply {
        setProperty("skeleton.project-routing.mode", "path")
        setProperty("skeleton.projects.app-a.schema", "app_a")
        setProperty("skeleton.projects.app-b.schema", "app_b")
        setProperty("skeleton.notification.advertising.sender-name", "Example Co.")
        setProperty("skeleton.projects.app-a.config.notification.push.types[0]", "app.only")
        setProperty("skeleton.projects.app-a.config.notification.advertising.types[0]", "promo.a")
        setProperty("skeleton.projects.app-a.config.notification.advertising.fallback-zone", "Asia/Seoul")
        setProperty("skeleton.projects.app-a.config.notification.advertising.body-suffix", "opt out in settings")
    }.let { ProjectRegistry.from(it, ProjectConfigKeys.SUPPORTED) }

    private val gates = AdvertisingGates(AdvertisingGate(AdvertisingProperties(types = listOf("promo.global"), senderName = "Example Co."), policy, null, clock), registry, policy, null, clock)

    private fun event(type: String) = NotificationEvent(
        topic = "t", type = type, recipientIds = setOf("acc_ok"), title = "Hello", message = "Body", createdAt = clock.now,
    )

    private fun <T> inProject(id: String, block: () -> T): T = ProjectContext.runIn(registry.byId(id)!!, block)

    private fun channel() = PushNotificationChannel(
        broker, properties, DefaultPushMessageFactory(properties, gates::current), devices, FakePushTypeMuteStore(), tasks, { listOf(FakePushSender(PushKinds.WEBPUSH)) }, gates::current,
        pushTypes = PushTypeScopes(properties, registry)::current,
    )

    @Test
    fun `a push type given by a project is pushed in that project only`() {
        devices.add("acc_ok", "inst_a_0123456789abcd")
        channel().use {
            inProject("app-b") { broker.publish(event("app.only")) }
            assertEquals(0, tasks.jobs.size)
            inProject("app-a") { broker.publish(event("app.only")) }
            assertEquals(1, tasks.jobs.size)
            inProject("app-a") { broker.publish(event("common.type")) }   // 프로젝트 목록이 공통 목록을 덮는다
            assertEquals(1, tasks.jobs.size)
        }
    }

    @Test
    fun `a type that only the project marks as advertising is held at night and carries the advertising mark`() {
        devices.add("acc_ok", "inst_a_0123456789abcd")
        channel().use { inProject("app-a") { broker.publish(event("promo.a")) } }

        val (job, runAt) = tasks.jobs.single()
        assertNotNull(runAt, "night advertising must be held")
        assertTrue(job.advertising)
        assertTrue(job.message.title.startsWith("(광고)"), job.message.title)
    }

    @Test
    fun `the same type is plain information in another project`() {
        devices.add("acc_ok", "inst_a_0123456789abcd")
        channel().use { inProject("app-b") { broker.publish(event("promo.a")) } }

        assertEquals(0, tasks.jobs.size)   // app-b 는 promo.a 를 푸시 종류로 두지 않았고 광고도 아니다
    }
}
