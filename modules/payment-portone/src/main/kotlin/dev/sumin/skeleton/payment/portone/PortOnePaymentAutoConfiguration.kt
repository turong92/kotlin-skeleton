package dev.sumin.skeleton.payment.portone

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
@EnableConfigurationProperties(PortOneProperties::class)
class PortOnePaymentAutoConfiguration {
    /** 켰어도 두 비밀 중 하나라도 비면 이 결제사만 서지 않는다 — 서버는 뜬다(다른 결제사는 그대로). */
    @Bean("portOnePaymentProvider")
    @ConditionalOnProperty(prefix = "skeleton.payment-portone", name = ["enabled"], havingValue = "true")
    @Conditional(PortOneSecretsConfigured::class, ProjectsNotConfigured::class)
    @ConditionalOnMissingBean(name = ["portOnePaymentProvider"])
    fun portOnePaymentProvider(httpClient: ExternalHttpClient, properties: PortOneProperties, time: ObjectProvider<TimeProvider>): PortOnePaymentProvider =
        PortOnePaymentProvider(httpClient, properties, time.getIfAvailable { TimeProvider.systemUtc() })

    /** 창 마감형인데 장부가 그렇게 모르거나 웹훅이 꺼져 있으면 기동 실패([PortOneWindowGuard]). */
    @Bean("portOneWindowGuard")
    @ConditionalOnProperty(prefix = "skeleton.payment-portone", name = ["enabled"], havingValue = "true")
    @ConditionalOnMissingBean(name = ["portOneWindowGuard"])
    fun portOneWindowGuard(properties: PortOneProperties, payment: ObjectProvider<PaymentProperties>): DeployGuard =
        PortOneWindowGuard(properties, payment.getIfAvailable { PaymentProperties() })

    /** 프로젝트 모드: 프로젝트마다 자기 `payment-portone.*` 로 만든다. 켜지 않았거나 비밀이 빈 프로젝트에는 없다. */
    @Bean
    @ConditionalOnMissingBean(name = ["portOneGatewaySource"])
    @Conditional(ProjectsConfigured::class)
    fun portOneGatewaySource(httpClient: ExternalHttpClient, time: ObjectProvider<TimeProvider>): PaymentGatewaySource =
        PaymentGatewaySource.of(listOf("payment-portone.api-secret", "payment-portone.webhook-secret"), listOf("payment-portone.store-id", "payment-portone.channel-key")) { settings ->
            val properties = settings.bind("skeleton.payment-portone", PortOneProperties::class.java)
            if (!properties.enabled || properties.apiSecret.isBlank() || properties.webhookSecret.isBlank()) {
                null
            } else {
                PortOnePaymentProvider(httpClient, properties, time.getIfAvailable { TimeProvider.systemUtc() })
            }
        }

    internal class PortOneSecretsConfigured : SpringBootCondition() {
        override fun getMatchOutcome(context: ConditionContext, metadata: AnnotatedTypeMetadata): ConditionOutcome {
            val missing = listOf("api-secret", "webhook-secret").filter { context.environment.getProperty("skeleton.payment-portone.$it").isNullOrBlank() }
            return if (missing.isEmpty()) ConditionOutcome.match("the PortOne secrets are set") else ConditionOutcome.noMatch("skeleton.payment-portone.$missing is empty")
        }
    }
}
