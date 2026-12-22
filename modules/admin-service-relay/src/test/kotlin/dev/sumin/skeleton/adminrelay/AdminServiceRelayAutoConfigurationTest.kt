package dev.sumin.skeleton.adminrelay

import dev.sumin.skeleton.common.authz.AuthzAutoConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner

class AdminServiceRelayAutoConfigurationTest {
    private val runner = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AuthzAutoConfiguration::class.java, AdminServiceRelayAutoConfiguration::class.java))

    @Test
    fun `빈은 하나 등록되고 설정 접두사가 묶인다`() {
        runner.withPropertyValues("skeleton.admin-service-relay.timeout=5s", "skeleton.admin-service-relay.max-request-bytes=2MB").run { context ->
            assertEquals(1, context.getBeansOfType(AdminServiceRelay::class.java).size)
            val properties = context.getBean(AdminServiceRelayProperties::class.java)
            assertEquals(5, properties.timeout.seconds)
            assertEquals(2 * 1024 * 1024, properties.maxRequestBytes.toBytes())
            assertEquals("", properties.serviceToken)
        }
    }
}
