package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.project.ProjectsConfigured
import dev.sumin.skeleton.common.project.ProjectsNotConfigured
import dev.sumin.skeleton.payment.PaymentGatewaySource
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionOutcome
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.SpringBootCondition
import org.springframework.boot.context.properties.EnableConfigurationProperties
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
    @ConditionalOnMissingBean(name = ["danalKeyGuard"])
    fun danalKeyGuard(properties: DanalProperties): DeployGuard = DanalKeyGuard(properties)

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
