package dev.sumin.skeleton.notification.broadcast

import dev.sumin.skeleton.common.audience.AudienceSource
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.common.project.ProjectConfigKeys
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.notification.NotificationAutoConfiguration
import dev.sumin.skeleton.notification.NotificationInboxRepository
import dev.sumin.skeleton.notification.advertising.AdvertisingConsent
import dev.sumin.skeleton.notification.advertising.AdvertisingConsentPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

/** 공지 종류 · 푸시 종류 · 광고 게이트 · 채널 이름이 지금 프로젝트 문맥에서 읽힌다. 프로젝트가 없으면 전역 값 그대로 */
class BroadcastProjectScopeTest {
    @Configuration(proxyBeanMethods = false)
    class Ports {
        @Bean fun store(): BroadcastStore = FakeBroadcastStore()
        @Bean fun tasks(): BroadcastTasks = RecordingTasks()
        @Bean fun access(): OperatorAccess = object : OperatorAccess { override fun permissionsOf(ref: OperatorRef) = emptySet<String>() }
        @Bean fun everyone(): AudienceSource = StaticAudience("everyone", listOf("acc_1"))
        @Bean fun consent(): AdvertisingConsentPolicy = AdvertisingConsentPolicy { _, _ -> AdvertisingConsent(send = true, night = true) }
        @Bean fun registry(environment: Environment): ProjectRegistry = ProjectRegistry.from(environment, ProjectConfigKeys.SUPPORTED)
    }

    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(NotificationAutoConfiguration::class.java, BroadcastAutoConfiguration::class.java))
        .withUserConfiguration(Ports::class.java)
        .withPropertyValues(
            "skeleton.notification.broadcast.enabled=true",
            "skeleton.notification.broadcast.types=notice.service",
            "skeleton.notification.push.types=notice.service",
            "skeleton.project-routing.mode=path",
            "skeleton.projects.app-a.schema=app_a",
            "skeleton.projects.app-b.schema=app_b",
            "skeleton.projects.app-a.config.notification.broadcast.types[0]=story.new",
            "skeleton.projects.app-a.config.notification.broadcast.channels[0]=push",
            "skeleton.projects.app-a.config.notification.push.types[0]=story.new",
            "skeleton.projects.app-a.config.notification.advertising.types[0]=story.new",
            "skeleton.projects.app-a.config.notification.advertising.fallback-zone=Asia/Seoul",
            "skeleton.projects.app-a.config.notification.advertising.body-suffix=opt out in settings",
            "skeleton.notification.advertising.types[0]=promo.global",
            "skeleton.notification.advertising.fallback-zone=Asia/Seoul",
            "skeleton.notification.advertising.sender-name=Example Co.",
            "skeleton.notification.advertising.body-suffix=common opt out",
        )

    private fun <T> inProject(registry: ProjectRegistry, id: String?, block: () -> T): T = if (id == null) block() else ProjectContext.runIn(registry.byId(id)!!, block)

    @Test
    fun `options and checks differ by project - a project list replaces the common one, another project and no project see the common values`() {
        runner.run { context ->
            val broadcasts = context.getBean(Broadcasts::class.java)
            val registry = context.getBean(ProjectRegistry::class.java)

            val a = inProject(registry, "app-a") { broadcasts.options() }
            assertEquals(listOf(BroadcastTypeOption("story.new", advertising = true, push = true)), a.types)
            assertEquals(listOf("push"), a.channels)

            val common = BroadcastTypeOption("notice.service", advertising = false, push = true)
            assertEquals(listOf(common), inProject(registry, "app-b") { broadcasts.options() }.types)
            assertEquals(listOf(common), broadcasts.options().types)
            assertTrue(broadcasts.options().channels.isEmpty())

            fun content(type: String, channels: List<String>) = BroadcastContent(type, "Title", "Body", null, channels, BroadcastAudience("everyone"))
            inProject(registry, "app-a") { broadcasts.create("acc_op", content("story.new", listOf("push"))) }
            assertEquals(BroadcastErrorCode.UNKNOWN_TYPE, assertFailsWith<BroadcastException> { inProject(registry, "app-a") { broadcasts.create("acc_op", content("notice.service", emptyList())) } }.errorCode)
            assertEquals(BroadcastErrorCode.UNKNOWN_TYPE, assertFailsWith<BroadcastException> { inProject(registry, "app-b") { broadcasts.create("acc_op", content("story.new", emptyList())) } }.errorCode)
            assertEquals(BroadcastErrorCode.UNKNOWN_CHANNEL, assertFailsWith<BroadcastException> { inProject(registry, "app-b") { broadcasts.create("acc_op", content("notice.service", listOf("push"))) } }.errorCode)
        }
    }

    @Test
    fun `the advertising mark comes from the project's own advertising types`() {
        runner.run { context ->
            val broadcasts = context.getBean(Broadcasts::class.java)
            val inbox = context.getBean(NotificationInboxRepository::class.java)
            val registry = context.getBean(ProjectRegistry::class.java)
            val content = { type: String -> BroadcastContent(type, "Hello", "Body", null, emptyList(), BroadcastAudience("everyone")) }

            val id = inProject(registry, "app-a") { broadcasts.create("acc_op", content("story.new")).id }
            inProject(registry, "app-a") { broadcasts.test("acc_op", id) }
            val title = inProject(registry, "app-a") { inbox.findByRecipient("acc_op").values.single().event.title }
            assertTrue(title!!.contains("(광고)"), title)

            val plain = inProject(registry, "app-b") { broadcasts.create("acc_op2", content("notice.service")).id }
            inProject(registry, "app-b") { broadcasts.test("acc_op2", plain) }
            assertEquals("[테스트] Hello", inProject(registry, "app-b") { inbox.findByRecipient("acc_op2").values.single().event.title })
        }
    }

    @Test
    fun `channels given by the common settings are allowed without any declaring module`() {
        runner.withPropertyValues("skeleton.notification.broadcast.channels=push").run { context ->
            val broadcasts = context.getBean(Broadcasts::class.java)
            assertEquals(listOf("push"), broadcasts.options().channels)
        }
    }

    @Test
    fun `a project whose advertising settings are incomplete stops the start`() {
        runner.withPropertyValues("skeleton.projects.app-b.config.notification.advertising.types[0]=x").run {
            assertTrue(generateSequence(it.startupFailure) { e -> e.cause }.any { e -> "app-b" in e.message.orEmpty() && "body-suffix" in e.message.orEmpty() })
        }
    }
}
