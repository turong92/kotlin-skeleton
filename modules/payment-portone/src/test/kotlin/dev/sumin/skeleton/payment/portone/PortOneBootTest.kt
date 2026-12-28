package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration
import dev.sumin.skeleton.payment.PaymentAutoConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import kotlin.test.Test

class PortOneBootTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(OutboundHttpAutoConfiguration::class.java, PaymentAutoConfiguration::class.java, PortOnePaymentAutoConfiguration::class.java))

    private val on = arrayOf(
        "skeleton.payment-portone.enabled=true",
        "skeleton.payment-portone.api-secret=test-api-secret",
        "skeleton.payment-portone.webhook-secret=$SECRET",
        "skeleton.payment-portone.store-id=store-test",
        "skeleton.payment-portone.channel-key=channel-key-test",
    )
    private val neutral = DeployContext(env = null, activeProfiles = emptySet())

    private fun problems(vararg extra: String): List<String> {
        var found: List<String> = emptyList()
        runner.withPropertyValues(*on, *extra).run { context ->
            assertThat(context).hasNotFailed()
            found = context.getBeansOfType(DeployGuard::class.java).values.filter { it.name == "payment-portone" }.single().problems(neutral)
        }
        return found
    }

    @Test
    fun `off by default and off while a secret is empty`() {
        runner.run { assertThat(it).doesNotHaveBean(PortOnePaymentProvider::class.java) }
        runner.withPropertyValues(*on, "skeleton.payment-portone.api-secret=").run { assertThat(it).doesNotHaveBean(PortOnePaymentProvider::class.java) }
    }

    @Test
    fun `on with the secrets and listed as closing at the window - no problem`() {
        runner.withPropertyValues(*on, "skeleton.payment.captures-at-window-providers=portone").run { assertThat(it).hasSingleBean(PortOnePaymentProvider::class.java) }
        assertThat(problems("skeleton.payment.captures-at-window-providers=portone")).isEmpty()
    }

    @Test
    fun `startup fails when the provider is not listed as closing at the window`() {
        assertThat(problems()).singleElement().asString()
            .contains("skeleton.payment.captures-at-window-providers").contains("portone").doesNotContain(SECRET)
    }

    @Test
    fun `startup fails when the webhook path is off`() {
        assertThat(problems("skeleton.payment.captures-at-window-providers=portone", "skeleton.payment.webhook.enabled=false")).singleElement().asString()
            .contains("skeleton.payment.webhook.enabled")
    }

    @Test
    fun `startup fails when the webhook secret does not decode to a key`() {
        assertThat(problems("skeleton.payment.captures-at-window-providers=portone", "skeleton.payment-portone.webhook-secret=whsec_not*base64")).singleElement().asString()
            .contains("skeleton.payment-portone.webhook-secret").doesNotContain("not*base64")
        assertThat(problems("skeleton.payment.captures-at-window-providers=portone", "skeleton.payment-portone.webhook-secret=whsec_")).singleElement().asString()
            .contains("skeleton.payment-portone.webhook-secret")
    }

    @Test
    fun `secrets are not printed`() {
        assertThat(properties().toString()).doesNotContain("test-api-secret").doesNotContain(SECRET)
    }
}
