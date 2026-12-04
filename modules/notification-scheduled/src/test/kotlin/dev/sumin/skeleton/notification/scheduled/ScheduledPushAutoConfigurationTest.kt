package dev.sumin.skeleton.notification.scheduled

import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.wake.OnRequestTask
import dev.sumin.skeleton.notification.NotificationAutoConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** 조립: 꺼짐 = 이 모듈이 없는 앱과 같다. 켰는데 저장소 · 종류가 틀리면 시작이 멈추고 무엇을 할지 말한다 */
class ScheduledPushAutoConfigurationTest {
    @Configuration(proxyBeanMethods = false)
    class Store {
        @Bean fun store(): ScheduledPushStore = FakeScheduledPushStore()
    }

    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(NotificationAutoConfiguration::class.java, ScheduledPushAutoConfiguration::class.java))
        .withBean(TimeProvider::class.java, { TimeProvider.systemUtc() })

    private fun failure(context: org.springframework.boot.test.context.assertj.AssertableApplicationContext): String =
        generateSequence(context.startupFailure) { it.cause }.mapNotNull { it.message }.joinToString(" | ")

    @Test
    fun `off by default adds nothing`() {
        runner.withUserConfiguration(Store::class.java).run { ctx ->
            assertEquals(0, ctx.getBeansOfType(ScheduledPushes::class.java).size)
            assertEquals(0, ctx.getBeansOfType(OnRequestTask::class.java).size)
        }
    }

    @Test
    fun `when on it wires the service, the sweep, its wake task and the erasure hook`() {
        runner.withUserConfiguration(Store::class.java).withPropertyValues("skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder").run { ctx ->
            ctx.getBean(ScheduledPushes::class.java)
            ctx.getBean(ScheduledPushSweep::class.java)
            assertEquals(listOf("notification-scheduled-sweep"), ctx.getBeansOfType(OnRequestTask::class.java).values.map { it.name })
            assertEquals("notification-scheduled", ctx.getBean(AccountErasureListener::class.java).name)
        }
    }

    @Test
    fun `on without a store or a type fails startup and says what to add`() {
        runner.withPropertyValues("skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder").run { ctx ->
            assertTrue(failure(ctx).contains("notification-scheduled-jdbc"))
        }
        runner.withUserConfiguration(Store::class.java).withPropertyValues("skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true").run { ctx ->
            assertTrue(failure(ctx).contains("scheduled.type"))
        }
    }

    @Test
    fun `on with nothing to run the sweep fails startup instead of silently never sending`() {
        runner.withUserConfiguration(Store::class.java).withPropertyValues("skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder").run { ctx ->
            assertTrue(failure(ctx).contains("scheduler") && failure(ctx).contains("on-request"))
        }
    }

    @Test
    fun `an advertising type outside the advertising list fails startup so the consent gate cannot be bypassed`() {
        runner.withUserConfiguration(Store::class.java)
            .withPropertyValues("skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder", "skeleton.notification.scheduled.advertising-type=reminder.ad")
            .run { ctx -> assertTrue(failure(ctx).contains("advertising.types")) }
    }

    @Test
    fun `a project with its own advertising settings fails startup because the sweep reads one table for every project`() {
        val projects = org.springframework.mock.env.MockEnvironment().apply {
            setProperty("skeleton.project-routing.mode", "path")
            setProperty("skeleton.projects.app-a.schema", "app_a")
            setProperty("skeleton.projects.app-a.config.notification.advertising.types[0]", "reminder.ad")
            setProperty("skeleton.projects.app-a.config.notification.advertising.fallback-zone", "Asia/Seoul")
            setProperty("skeleton.projects.app-a.config.notification.advertising.body-suffix", "opt out")
            setProperty("skeleton.notification.advertising.sender-name", "Example Co.")
        }.let { dev.sumin.skeleton.common.project.ProjectRegistry.from(it, dev.sumin.skeleton.common.project.ProjectConfigKeys.SUPPORTED) }
        runner.withUserConfiguration(Store::class.java)
            .withBean(dev.sumin.skeleton.common.project.ProjectRegistry::class.java, { projects })
            .withBean(dev.sumin.skeleton.notification.advertising.AdvertisingConsentPolicy::class.java, { dev.sumin.skeleton.notification.advertising.AdvertisingConsentPolicy { _, _ -> dev.sumin.skeleton.notification.advertising.AdvertisingConsent(true, false) } })
            .withPropertyValues(
                "skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder",
                "skeleton.notification.advertising.types[0]=reminder.ad", "skeleton.notification.advertising.sender-name=Example Co.", "skeleton.notification.advertising.fallback-zone=Asia/Seoul",
                "skeleton.notification.advertising.body-suffix=common opt out",
            )
            .run { ctx -> assertTrue(failure(ctx).contains("app-a") && failure(ctx).contains("scheduled"), failure(ctx)) }
    }

    @Test
    fun `a daily limit needs the finished rows kept for at least a day`() {
        runner.withUserConfiguration(Store::class.java)
            .withPropertyValues("skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder", "skeleton.notification.scheduled.daily-limit=3", "skeleton.notification.scheduled.keep-finished=1h")
            .run { ctx -> assertTrue(failure(ctx).contains("keep-finished")) }
    }

    @Test
    fun `a daily limit of zero fails startup`() {
        runner.withUserConfiguration(Store::class.java)
            .withPropertyValues("skeleton.job-queue.mode=on-request", "skeleton.notification.scheduled.enabled=true", "skeleton.notification.scheduled.type=reminder", "skeleton.notification.scheduled.daily-limit=0")
            .run { ctx -> assertTrue(failure(ctx).contains("daily-limit")) }
    }
}
