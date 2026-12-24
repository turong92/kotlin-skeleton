package dev.sumin.skeleton.ai.anthropic

import dev.sumin.skeleton.ai.provider.AiHttp
import dev.sumin.skeleton.ai.provider.AiHttpClientCustomizer
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.http.ExternalHttpClientCustomizer
import java.time.Duration
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.util.unit.DataSize

@ConfigurationProperties("skeleton.ai-anthropic")
data class AnthropicAiProperties(
    /** 비우면 꺼짐 — 아무 데도 보내지 않는다 */
    val apiKey: String = "",
    /** 키를 넣으면 필수. 값 · 능력 · 은퇴 날짜가 모델마다 달라 기본값을 두지 않는다 */
    val model: String = "",
    val baseUrl: String = "https://api.anthropic.com",
    /** 연결부터 본문을 다 받을 때까지. 요청이 `AiRequest.timeout` 을 주면 그쪽을 쓴다 */
    val timeout: Duration = Duration.ofSeconds(30),
    val maxResponseSize: DataSize = DataSize.ofMegabytes(1),
    /** 공들이는 정도(`low` · `medium` …). 받는 값이 모델마다 달라 비우면 보내지 않는다 */
    val effort: String = "",
) {
    override fun toString(): String =
        "AnthropicAiProperties(apiKey=${if (apiKey.isBlank()) "" else "***"}, model=$model, baseUrl=$baseUrl, timeout=$timeout, " +
            "maxResponseSize=$maxResponseSize, effort=$effort)"
}

@AutoConfiguration(afterName = ["dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration"])
@ConditionalOnBean(ExternalHttpClient::class)
@EnableConfigurationProperties(AnthropicAiProperties::class)
class AnthropicAiAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = ["anthropicAiHttpClientCustomizer"])
    fun anthropicAiHttpClientCustomizer(properties: AnthropicAiProperties): ExternalHttpClientCustomizer =
        AiHttpClientCustomizer(CLIENT_NAME, properties.maxResponseSize)

    @Bean
    @ConditionalOnMissingBean
    fun anthropicAiProvider(properties: AnthropicAiProperties, http: ExternalHttpClient): AnthropicAiProvider {
        require(properties.apiKey.isBlank() || properties.model.isNotBlank()) {
            "skeleton.ai-anthropic.model is required when skeleton.ai-anthropic.api-key is set."
        }
        if (properties.apiKey.isNotBlank()) AiHttp.requireSecure("skeleton.ai-anthropic.base-url", properties.baseUrl)
        return AnthropicAiProvider(properties, AiHttp(http, CLIENT_NAME, properties.timeout))
    }

    private companion object {
        const val CLIENT_NAME = "ai-anthropic"
    }
}
