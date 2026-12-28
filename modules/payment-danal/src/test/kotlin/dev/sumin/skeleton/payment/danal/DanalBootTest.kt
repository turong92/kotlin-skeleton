package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration
import dev.sumin.skeleton.payment.PaymentAutoConfiguration
import kotlin.test.Test
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class DanalBootTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(OutboundHttpAutoConfiguration::class.java, PaymentAutoConfiguration::class.java, DanalPaymentAutoConfiguration::class.java))

    private val on = arrayOf(
        "skeleton.payment-danal.enabled=true",
        "skeleton.payment-danal.secret-key=SK_LIVE_abc",
        "skeleton.payment-danal.client-key=CL_LIVE_abc",
        "skeleton.payment-danal.merchant-id=A010084435",
    )
    private val neutral = DeployContext(env = null, activeProfiles = emptySet())

    /** 가드는 컨텍스트가 살아 있을 때 읽는다(장부가 있는지를 컨텍스트에 묻는다) - 안에서 읽은 답을 돌려준다. */
    private fun guard(vararg extra: String): DeployGuard {
        var found: DeployGuard? = null
        runner.withPropertyValues(*on, *extra).run { context ->
            assertThat(context).hasNotFailed()
            val live = context.getBeansOfType(DeployGuard::class.java).values.single { it.name == "payment-danal" }
            val problems = live.problems(neutral)
            val warnings = live.warnings(neutral)
            found = object : DeployGuard {
                override val name = live.name
                override fun problems(context: DeployContext) = problems
                override fun warnings(context: DeployContext) = warnings
            }
        }
        return found!!
    }

    @Test
    fun `off by default and off while the secret key or the merchant id is empty`() {
        runner.run { assertThat(it).doesNotHaveBean(DanalPaymentProvider::class.java) }
        runner.withPropertyValues(*on, "skeleton.payment-danal.secret-key=").run { assertThat(it).doesNotHaveBean(DanalPaymentProvider::class.java) }
        runner.withPropertyValues(*on, "skeleton.payment-danal.merchant-id=").run { assertThat(it).doesNotHaveBean(DanalPaymentProvider::class.java) }
    }

    @Test
    fun `on with well shaped keys - no problem and no warning`() {
        runner.withPropertyValues(*on).run { assertThat(it).hasSingleBean(DanalPaymentProvider::class.java) }
        val g = guard()
        assertThat(g.problems(neutral)).isEmpty()
        assertThat(g.warnings(neutral)).isEmpty()
    }

    @Test
    fun `a client key in the secret slot fails startup without printing it`() {
        assertThat(guard("skeleton.payment-danal.secret-key=CL_LIVE_abc").problems(neutral)).singleElement().asString()
            .contains("skeleton.payment-danal.secret-key").contains("CL_").doesNotContain("CL_LIVE_abc")
    }

    @Test
    fun `a secret key that does not start with SK_ fails startup`() {
        assertThat(guard("skeleton.payment-danal.secret-key=whatever").problems(neutral)).singleElement().asString()
            .contains("skeleton.payment-danal.secret-key").contains("SK_").doesNotContain("whatever")
    }

    @Test
    fun `a secret key in the public client key slot fails startup`() {
        assertThat(guard("skeleton.payment-danal.client-key=SK_LIVE_abc").problems(neutral)).singleElement().asString()
            .contains("skeleton.payment-danal.client-key").doesNotContain("SK_LIVE_abc")
    }

    @Test
    fun `a test secret key outside test mode is only a warning`() {
        val g = guard("skeleton.payment-danal.secret-key=SK_TEST_abc")
        assertThat(g.problems(neutral)).isEmpty()
        assertThat(g.warnings(neutral)).singleElement().asString().contains("skeleton.payment-danal.test-mode").doesNotContain("SK_TEST_abc")
        assertThat(guard("skeleton.payment-danal.secret-key=SK_TEST_abc", "skeleton.payment-danal.test-mode=true").warnings(neutral)).isEmpty()
    }

    @Test
    fun `the secret is not printed`() {
        assertThat(properties().toString()).doesNotContain(SECRET)
    }
}
