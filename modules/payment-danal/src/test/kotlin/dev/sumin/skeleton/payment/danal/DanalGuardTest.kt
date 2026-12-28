package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration
import dev.sumin.skeleton.common.project.ProjectAutoConfiguration
import dev.sumin.skeleton.payment.PaymentAutoConfiguration
import java.time.Duration
import kotlin.test.Test
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/** 프로젝트 모드의 키 가드와, 장부가 있을 때의 시간 겹침 검사. */
class DanalGuardTest {
    private val neutral = DeployContext(env = null, activeProfiles = emptySet())

    private fun projects() = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ProjectAutoConfiguration::class.java, OutboundHttpAutoConfiguration::class.java, PaymentAutoConfiguration::class.java, DanalPaymentAutoConfiguration::class.java))
        .withPropertyValues(
            "skeleton.projects.a.hosts=a.test", "skeleton.projects.a.schema=pa",
            "skeleton.projects.b.hosts=b.test", "skeleton.projects.b.schema=pb",
            "skeleton.payment-danal.enabled=true",
            "skeleton.projects.a.config.payment-danal.enabled=true",
            "skeleton.projects.a.config.payment-danal.secret-key=SK_LIVE_a",
            "skeleton.projects.a.config.payment-danal.merchant-id=A010084435",
            "skeleton.projects.a.config.payment-danal.client-key=SK_LIVE_leak",
        )

    @Test
    fun `a project with a secret key in its public client key slot fails startup naming the project`(): Unit =
        projects().run { ctx ->
            assertThat(ctx).hasNotFailed()
            val guards = ctx.getBeansOfType(DeployGuard::class.java).values.filter { it.name == "payment-danal" }
            val problems = guards.single().problems(neutral)
            assertThat(problems).singleElement().asString()
                .startsWith("project 'a': ").contains("payment-danal.client-key").doesNotContain("SK_LIVE_leak")
            assertThat(ctx).doesNotHaveBean("danalKeyGuard")
        }.let { }

    private fun guard(confirm: Duration = Duration.ofSeconds(10), refund: Duration = Duration.ofSeconds(10), ledger: Boolean = true) = DanalKeyGuard(
        properties = properties().copy(secretKey = "SK_LIVE_x", testMode = false, confirmTimeout = confirm, refundTimeout = refund),
        ledgerPresent = { ledger },
        reconcileFirstDelay = { Duration.ofSeconds(60) },
        refundSettleDelay = { Duration.ofMinutes(2) },
    )

    @Test
    fun `a confirm timeout as long as the first reconcile delay fails startup while the ledger is present`(): Unit {
        assertThat(guard().problems(neutral)).isEmpty()
        assertThat(guard(confirm = Duration.ofSeconds(60)).problems(neutral)).singleElement().asString()
            .contains("skeleton.payment.reconcile.first-delay").contains("skeleton.payment-danal.confirm-timeout")
        assertThat(guard(confirm = Duration.ofSeconds(60), ledger = false).problems(neutral)).isEmpty()
    }

    @Test
    fun `a refund timeout as long as the settle delay fails startup while the ledger is present`(): Unit =
        assertThat(guard(refund = Duration.ofMinutes(2)).problems(neutral)).singleElement().asString()
            .contains("skeleton.payment.refund.settle-delay").contains("skeleton.payment-danal.refund-timeout").let { }
}
