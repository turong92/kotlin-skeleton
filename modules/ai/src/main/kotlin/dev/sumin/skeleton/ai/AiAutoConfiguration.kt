package dev.sumin.skeleton.ai

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

@ConfigurationProperties("skeleton.ai")
data class AiProperties(
    /** 어댑터가 둘 이상일 때 쓸 공급자(`gemini` · `anthropic`). 하나뿐이면 비워도 그것을 쓴다 */
    val provider: String = "",
)

@AutoConfiguration
@EnableConfigurationProperties(AiProperties::class)
class AiAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun aiClient(
        properties: AiProperties,
        providers: ObjectProvider<AiProvider>,
        listeners: ObjectProvider<AiUsageListener>,
    ): AiClient = DefaultAiClient(choose(properties.provider.trim(), providers.orderedStream().toList()), listeners.orderedStream().toList())

    private fun choose(wanted: String, providers: List<AiProvider>): AiProvider? {
        val ids = providers.map { it.id }.sorted()
        if (wanted.isNotEmpty()) {
            return requireNotNull(providers.find { it.id == wanted }) {
                "skeleton.ai.provider=$wanted is not on the classpath. Available: ${ids.ifEmpty { listOf("none — add an ai-* adapter module") }.joinToString()}."
            }
        }
        // 둘 다 있는데 고르지 않았으면 추측해서 사용자의 글을 어느 회사로 보내지 않는다
        if (providers.size > 1 && providers.any { it.configured }) log.warn("AI is off: several providers {} are present but skeleton.ai.provider is not set.", ids)
        return providers.singleOrNull()
    }

    private companion object {
        val log = LoggerFactory.getLogger(AiAutoConfiguration::class.java)
    }
}
