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
    /**
     * 공급자 → 거기로 보낼 용도들([AiRequest.purpose]). 안 적은 용도는 [provider] 로 간다.
     * 용도를 키로 두지 않는 까닭: 스프링이 맵 키의 `_` 를 지우고 env 로는 `-` 를 못 적어, 어긋난 용도가 소리 없이 기본 회사로 간다. 공급자 이름은 기동 때 맞춰 볼 수 있다
     */
    val purposes: Map<String, List<String>> = emptyMap(),
)

@AutoConfiguration
@EnableConfigurationProperties(AiProperties::class)
class AiAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun aiClient(
        properties: AiProperties,
        providers: ObjectProvider<AiProvider>,
        gate: ObjectProvider<AiCallGate>,
        listeners: ObjectProvider<AiUsageListener>,
    ): AiClient {
        val present = providers.orderedStream().toList()
        return DefaultAiClient(
            byPurpose = byPurpose(properties.purposes, present),
            default = default(properties.provider.trim(), present),
            announceDefault = properties.provider.isNotBlank(),
            gate = gate.getIfAvailable { AiCallGate { _, _, _ -> true } },
            listeners = listeners.orderedStream().toList(),
        )
    }

    private fun byPurpose(purposes: Map<String, List<String>>, providers: List<AiProvider>): Map<String, AiProvider> = buildMap {
        for ((id, names) in purposes) {
            val provider = find("skeleton.ai.purposes.$id", id, providers)
            for (name in names) {
                require(AiRequest.PURPOSE.matches(name)) { "skeleton.ai.purposes.$id has '$name', which no AiRequest.purpose can match." }
                require(put(name, provider) == null) { "skeleton.ai.purposes lists '$name' more than once." }
            }
        }
    }

    private fun default(wanted: String, providers: List<AiProvider>): AiProvider? {
        if (wanted.isNotEmpty()) return find("skeleton.ai.provider=$wanted", wanted, providers)
        // 둘 다 있는데 고르지 않았으면 추측해서 사용자의 글을 어느 회사로 보내지 않는다
        if (providers.size > 1 && providers.any { it.configured }) {
            log.warn("AI is off for every purpose not listed in skeleton.ai.purposes: several providers {} are present but skeleton.ai.provider is not set.", ids(providers))
        }
        return providers.singleOrNull()
    }

    private fun find(setting: String, id: String, providers: List<AiProvider>): AiProvider =
        requireNotNull(providers.find { it.id == id }) {
            "$setting is not on the classpath. Available: ${ids(providers).ifEmpty { listOf("none — add an ai-* adapter module") }.joinToString()}."
        }

    private fun ids(providers: List<AiProvider>): List<String> = providers.map { it.id }.sorted()

    private companion object {
        val log = LoggerFactory.getLogger(AiAutoConfiguration::class.java)
    }
}
