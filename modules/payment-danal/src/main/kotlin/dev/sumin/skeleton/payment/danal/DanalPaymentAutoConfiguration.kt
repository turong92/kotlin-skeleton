package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.project.ProjectsConfigured
import dev.sumin.skeleton.common.project.ProjectsNotConfigured
import dev.sumin.skeleton.payment.PaymentGatewaySource
import dev.sumin.skeleton.payment.PaymentProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionOutcome
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.SpringBootCondition
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.core.type.AnnotatedTypeMetadata

@AutoConfiguration
@EnableConfigurationProperties(DanalProperties::class)
class DanalPaymentAutoConfiguration {
    /** 켰어도 비밀 키나 가맹점 id(CPID)가 비면 이 결제사만 서지 않는다 - 서버는 뜬다(다른 결제사는 그대로). */
    @Bean("danalPaymentProvider")
    @ConditionalOnProperty(prefix = "skeleton.payment-danal", name = ["enabled"], havingValue = "true")
    @Conditional(DanalSettingsConfigured::class, ProjectsNotConfigured::class)
    @ConditionalOnMissingBean(name = ["danalPaymentProvider"])
    fun danalPaymentProvider(httpClient: ExternalHttpClient, properties: DanalProperties): DanalPaymentProvider =
        DanalPaymentProvider(httpClient, properties)

    /** 키가 서로 바뀌어 들어가면 기동 실패([DanalKeyGuard]). */
    @Bean("danalKeyGuard")
    @ConditionalOnProperty(prefix = "skeleton.payment-danal", name = ["enabled"], havingValue = "true")
    @Conditional(ProjectsNotConfigured::class)
    @ConditionalOnMissingBean(name = ["danalKeyGuard"])
    fun danalKeyGuard(properties: DanalProperties, applicationContext: ApplicationContext, paymentProperties: ObjectProvider<PaymentProperties>): DeployGuard =
        guard(properties, applicationContext, paymentProperties)

    /** 프로젝트 모드의 키 가드: 다날을 켠 프로젝트마다 같은 규칙을 본다 - 메시지 앞에 `project '<id>': ` */
    @Bean
    @ConditionalOnMissingBean(name = ["danalProjectKeyGuard"])
    @Conditional(ProjectsConfigured::class)
    fun danalProjectKeyGuard(projects: ProjectRegistry, applicationContext: ApplicationContext, paymentProperties: ObjectProvider<PaymentProperties>): DeployGuard {
        val guards = projects.scopedFrom("skeleton.payment-danal", DanalProperties::class.java) { _, properties -> guard(properties, applicationContext, paymentProperties) }
        return object : DeployGuard {
            override val name = "payment-danal"
            override fun problems(context: DeployContext) = perProject { it.problems(context) }
            override fun warnings(context: DeployContext) = perProject { it.warnings(context) }
            private fun perProject(of: (DanalKeyGuard) -> List<String>) =
                projects.active.filter { projects.bind(it, "skeleton.payment-danal", DanalProperties::class.java).enabled }
                    .flatMap { project -> of(guards.of(project)).map { "project '${project.id}': $it" } }
        }
    }

    private fun guard(properties: DanalProperties, applicationContext: ApplicationContext, paymentProperties: ObjectProvider<PaymentProperties>) = DanalKeyGuard(
        properties = properties,
        ledgerPresent = { LedgerPresence.present(applicationContext) },
        // 문자열 키가 아니라 묶인 PaymentProperties 에서 읽는다 - 이름을 고쳐도 가드가 말없이 기본값을 보지 않게
        reconcileFirstDelay = { paymentProperties.getIfAvailable { PaymentProperties() }.reconcile.firstDelay },
        refundSettleDelay = { paymentProperties.getIfAvailable { PaymentProperties() }.refund.settleDelay },
    )

    /** 프로젝트 모드: 프로젝트마다 자기 `payment-danal.*` 로 만든다. 켜지 않았거나 비밀 키 · 가맹점 id 가 빈 프로젝트에는 없다. */
    @Bean
    @ConditionalOnMissingBean(name = ["danalGatewaySource"])
    @Conditional(ProjectsConfigured::class)
    fun danalGatewaySource(httpClient: ExternalHttpClient): PaymentGatewaySource =
        PaymentGatewaySource.of(listOf("payment-danal.secret-key"), listOf("payment-danal.client-key", "payment-danal.merchant-id")) { settings ->
            val properties = settings.bind("skeleton.payment-danal", DanalProperties::class.java)
            if (!properties.enabled || properties.secretKey.isBlank() || properties.merchantId.isBlank()) null else DanalPaymentProvider(httpClient, properties)
        }

    internal class DanalSettingsConfigured : SpringBootCondition() {
        override fun getMatchOutcome(context: ConditionContext, metadata: AnnotatedTypeMetadata): ConditionOutcome {
            val missing = listOf("secret-key", "merchant-id").filter { context.environment.getProperty("skeleton.payment-danal.$it").isNullOrBlank() }
            return if (missing.isEmpty()) ConditionOutcome.match("the Danal secret key and merchant id are set") else ConditionOutcome.noMatch("skeleton.payment-danal.$missing is empty")
        }
    }
}
