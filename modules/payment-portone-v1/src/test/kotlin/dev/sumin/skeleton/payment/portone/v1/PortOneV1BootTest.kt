package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration
import dev.sumin.skeleton.payment.PaymentAutoConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import kotlin.test.Test

class PortOneV1BootTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(OutboundHttpAutoConfiguration::class.java, PaymentAutoConfiguration::class.java, PortOneV1PaymentAutoConfiguration::class.java))

    private val on = arrayOf(
        "skeleton.payment-portone-v1.enabled=true",
        "skeleton.payment-portone-v1.imp-key=test-imp-key",
        "skeleton.payment-portone-v1.imp-secret=test-imp-secret",
        "skeleton.payment-portone-v1.imp-code=imp00000000",
        "skeleton.payment.webhook.path-token=$PATH_TOKEN",
    )
    private val listed = "skeleton.payment.captures-at-window-providers=portone-v1"
    private val neutral = DeployContext(env = null, activeProfiles = emptySet())

    private fun problems(vararg extra: String): List<String> {
        var found: List<String> = emptyList()
        runner.withPropertyValues(*on, *extra).run { context ->
            assertThat(context).hasNotFailed()
            found = context.getBeansOfType(DeployGuard::class.java).values.filter { it.name == "payment-portone-v1" }.single().problems(neutral)
        }
        return found
    }

    @Test
    fun `off by default and off while a secret is empty`() {
        runner.run { assertThat(it).doesNotHaveBean(PortOneV1PaymentProvider::class.java) }
        runner.withPropertyValues(*on, listed, "skeleton.payment-portone-v1.imp-secret=").run { assertThat(it).doesNotHaveBean(PortOneV1PaymentProvider::class.java) }
    }

    @Test
    fun `on with the secrets listed as closing at the window and a webhook path token - no problem`() {
        runner.withPropertyValues(*on, listed).run { assertThat(it).hasSingleBean(PortOneV1PaymentProvider::class.java) }
        assertThat(problems(listed)).isEmpty()
    }

    @Test
    fun `startup fails when the provider is not listed as closing at the window`() {
        assertThat(problems()).singleElement().asString()
            .contains("skeleton.payment.captures-at-window-providers").contains("portone-v1").doesNotContain("test-imp-secret")
    }

    @Test
    fun `startup fails when the webhook path is off`() {
        assertThat(problems(listed, "skeleton.payment.webhook.enabled=false")).singleElement().asString().contains("skeleton.payment.webhook.enabled")
    }

    @Test
    fun `startup fails when the unsigned webhook has no path token to reach it`() {
        assertThat(problems(listed, "skeleton.payment.webhook.path-token=")).singleElement().asString()
            .contains("skeleton.payment.webhook.path-token").doesNotContain(PATH_TOKEN)
    }

    @Test
    fun `secrets are not printed`() {
        assertThat(properties().toString()).doesNotContain("test-imp-key").doesNotContain("test-imp-secret")
    }

    private companion object {
        const val PATH_TOKEN = "path-token-abcdefghijklmnopqrstuvwxyz"
    }
}
