package dev.sumin.skeleton.ai.gemini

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

@ConfigurationProperties("skeleton.ai-gemini")
data class GeminiAiProperties(
    /** 비우면 꺼짐 — 아무 데도 보내지 않는다 */
    val apiKey: String = "",
    /** 키를 넣으면 필수. 값 · 능력 · 은퇴 날짜가 모델마다 달라 기본값을 두지 않는다 */
    val model: String = "",
    val baseUrl: String = "https://generativelanguage.googleapis.com",
    /** 연결부터 본문을 다 받을 때까지. 요청이 `AiRequest.timeout` 을 주면 그쪽을 쓴다 */
    val timeout: Duration = Duration.ofSeconds(30),
    val maxResponseSize: DataSize = DataSize.ofMegabytes(1),
    /** 생각 깊이(`minimal` · `low` …). 받는 값이 모델마다 달라 비우면 보내지 않는다 */
    val thinkingLevel: String = "",
) {
    override fun toString(): String =
        "GeminiAiProperties(apiKey=${if (apiKey.isBlank()) "" else "***"}, model=$model, baseUrl=$baseUrl, timeout=$timeout, " +
            "maxResponseSize=$maxResponseSize, thinkingLevel=$thinkingLevel)"
}

@AutoConfiguration(afterName = ["dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration"])
@ConditionalOnBean(ExternalHttpClient::class)
@EnableConfigurationProperties(GeminiAiProperties::class)
class GeminiAiAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = ["geminiAiHttpClientCustomizer"])
    fun geminiAiHttpClientCustomizer(properties: GeminiAiProperties): ExternalHttpClientCustomizer =
        AiHttpClientCustomizer(CLIENT_NAME, properties.maxResponseSize)

    @Bean
    @ConditionalOnMissingBean
    fun geminiAiProvider(properties: GeminiAiProperties, http: ExternalHttpClient): GeminiAiProvider {
        require(properties.apiKey.isBlank() || MODEL.matches(properties.model.trim())) {
            "skeleton.ai-gemini.model must be a model name when skeleton.ai-gemini.api-key is set."
        }
        if (properties.apiKey.isNotBlank()) AiHttp.requireSecure("skeleton.ai-gemini.base-url", properties.baseUrl)
        return GeminiAiProvider(properties, AiHttp(http, CLIENT_NAME, properties.timeout))
    }

    private companion object {
        const val CLIENT_NAME = "ai-gemini"

        /** 주소 경로에 그대로 들어간다 */
        val MODEL = Regex("[A-Za-z0-9._-]+")
    }
}
