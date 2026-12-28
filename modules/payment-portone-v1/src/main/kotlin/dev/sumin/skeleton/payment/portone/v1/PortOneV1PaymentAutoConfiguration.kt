package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.project.ProjectsConfigured
import dev.sumin.skeleton.common.project.ProjectsNotConfigured
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.payment.PaymentGatewaySource
import dev.sumin.skeleton.payment.PaymentProperties
import org.springframework.beans.factory.ObjectProvider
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
@EnableConfigurationProperties(PortOneV1Properties::class)
class PortOneV1PaymentAutoConfiguration {
    /** 켰어도 두 비밀 중 하나라도 비면 이 결제사만 서지 않는다 — 서버는 뜬다(다른 결제사는 그대로). */
    @Bean("portOneV1PaymentProvider")
    @ConditionalOnProperty(prefix = "skeleton.payment-portone-v1", name = ["enabled"], havingValue = "true")
    @Conditional(PortOneV1SecretsConfigured::class, ProjectsNotConfigured::class)
    @ConditionalOnMissingBean(name = ["portOneV1PaymentProvider"])
    fun portOneV1PaymentProvider(httpClient: ExternalHttpClient, properties: PortOneV1Properties, time: ObjectProvider<TimeProvider>): PortOneV1PaymentProvider =
        PortOneV1PaymentProvider(httpClient, properties, time.getIfAvailable { TimeProvider.systemUtc() })

    /** 창 마감형인데 장부가 그렇게 모르거나 서명 없는 웹훅이 닿을 수 없으면 기동 실패([PortOneV1WindowGuard]). */
    @Bean("portOneV1WindowGuard")
    @ConditionalOnProperty(prefix = "skeleton.payment-portone-v1", name = ["enabled"], havingValue = "true")
    @ConditionalOnMissingBean(name = ["portOneV1WindowGuard"])
    fun portOneV1WindowGuard(properties: PortOneV1Properties, payment: ObjectProvider<PaymentProperties>): DeployGuard =
        PortOneV1WindowGuard(properties, payment.getIfAvailable { PaymentProperties() })

    /** 프로젝트 모드: 프로젝트마다 자기 `payment-portone-v1.*` 로 만든다. 켜지 않았거나 비밀이 빈 프로젝트에는 없다. */
    @Bean
    @ConditionalOnMissingBean(name = ["portOneV1GatewaySource"])
    @Conditional(ProjectsConfigured::class)
    fun portOneV1GatewaySource(httpClient: ExternalHttpClient, time: ObjectProvider<TimeProvider>): PaymentGatewaySource =
        PaymentGatewaySource.of(listOf("payment-portone-v1.imp-key", "payment-portone-v1.imp-secret"), listOf("payment-portone-v1.imp-code", "payment-portone-v1.channel-key")) { settings ->
            val properties = settings.bind("skeleton.payment-portone-v1", PortOneV1Properties::class.java)
            if (!properties.enabled || properties.impKey.isBlank() || properties.impSecret.isBlank()) {
                null
            } else {
                PortOneV1PaymentProvider(httpClient, properties, time.getIfAvailable { TimeProvider.systemUtc() })
            }
        }

    internal class PortOneV1SecretsConfigured : SpringBootCondition() {
        override fun getMatchOutcome(context: ConditionContext, metadata: AnnotatedTypeMetadata): ConditionOutcome {
            val missing = listOf("imp-key", "imp-secret").filter { context.environment.getProperty("skeleton.payment-portone-v1.$it").isNullOrBlank() }
            return if (missing.isEmpty()) ConditionOutcome.match("the PortOne V1 secrets are set") else ConditionOutcome.noMatch("skeleton.payment-portone-v1.$missing is empty")
        }
    }
}
