package dev.sumin.skeleton.screening

import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.common.authz.PermissionDeclaration
import dev.sumin.skeleton.screening.web.ScreeningAdminAutoConfiguration
import dev.sumin.skeleton.screening.web.ScreeningAdminController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** 조립: 꺼짐 = 이 모듈이 없는 앱과 같다. 켰는데 저장소가 없으면 시작이 멈추고 무엇을 얹을지 말한다. 운영자 경로는 자기 스위치가 켜져야 열린다 */
class ScreeningAutoConfigurationTest {
    @Configuration(proxyBeanMethods = false)
    class Ports {
        @Bean fun store(): ScreeningStore = FakeScreeningStore()
        @Bean fun access(): OperatorAccess = object : OperatorAccess { override fun permissionsOf(ref: OperatorRef) = emptySet<String>() }
    }

    private val runner = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ScreeningAutoConfiguration::class.java, ScreeningAdminAutoConfiguration::class.java))

    private fun failure(context: AssertableWebApplicationContext): String = generateSequence(context.startupFailure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }

    @Test
    fun `off by default - no bean at all`() {
        runner.withUserConfiguration(Ports::class.java).run {
            assertTrue(it.getBeanNamesForType(Screening::class.java).isEmpty())
            assertTrue(it.getBeanNamesForType(ScreeningAdminController::class.java).isEmpty())
        }
    }

    @Test
    fun `on without a store - startup stops and names the module to add`() {
        runner.withPropertyValues("skeleton.screening.enabled=true").run {
            assertTrue("screening-jdbc" in failure(it), failure(it))
        }
    }

    @Test
    fun `on with a store - the service exists, the admin path only with its own switch`() {
        runner.withPropertyValues("skeleton.screening.enabled=true").withUserConfiguration(Ports::class.java).run {
            assertEquals(1, it.getBeanNamesForType(Screening::class.java).size)
            assertTrue(it.getBeanNamesForType(ScreeningAdminController::class.java).isEmpty())
        }
        runner.withPropertyValues("skeleton.screening.enabled=true", "skeleton.screening.admin.enabled=true").withUserConfiguration(Ports::class.java).run {
            assertEquals(1, it.getBeanNamesForType(ScreeningAdminController::class.java).size)
            val declared = it.getBeansOfType(PermissionDeclaration::class.java).values.single()
            assertEquals(listOf("screening.read", "screening.manage"), declared.permissions.map { p -> p.key })
        }
    }
}
