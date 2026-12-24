package dev.sumin.skeleton.ai.gemini

import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiPart
import dev.sumin.skeleton.ai.AiProvider
import dev.sumin.skeleton.ai.AiRequest
import dev.sumin.skeleton.ai.AiResult
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.ai.provider.AiHttp
import java.util.Base64
import tools.jackson.databind.JsonNode

/** Gemini API(`generateContent`)를 API 키로 부른다. Vertex AI 는 아니다 — 필요하면 앱이 [AiProvider] 빈을 낸다. */
class GeminiAiProvider(private val properties: GeminiAiProperties, private val http: AiHttp) : AiProvider {
    override val id = "gemini"
    override val configured: Boolean get() = properties.apiKey.isNotBlank()
    override val model = properties.model.trim()

    private val url = "${properties.baseUrl.trim().trimEnd('/')}/v1beta/models/$model:generateContent"

    override fun answer(request: AiRequest): AiResult =
        http.post(url, mapOf("x-goog-api-key" to properties.apiKey.trim()), body(request), request.timeout, ::read)

    private fun body(request: AiRequest): Map<String, Any> = mapOf(
        "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to request.system))),
        "contents" to listOf(mapOf("role" to "user", "parts" to request.parts.map(::part))),
        "generationConfig" to buildMap {
            put("maxOutputTokens", request.maxOutputTokens)
            put("responseMimeType", "application/json")
            put("responseJsonSchema", request.schema)
            request.temperature?.let { put("temperature", it) }
            properties.thinkingLevel.trim().takeIf { it.isNotEmpty() }?.let { put("thinkingConfig", mapOf("thinkingLevel" to it)) }
        },
    )

    private fun part(part: AiPart): Map<String, Any> = when (part) {
        is AiPart.Text -> mapOf("text" to part.text)
        is AiPart.Image -> mapOf("inlineData" to mapOf("mimeType" to part.mimeType, "data" to Base64.getEncoder().encodeToString(part.bytes)))
    }

    private fun read(json: JsonNode): AiResult {
        val usage = json.path("usageMetadata")
        // 생각 토큰은 따로 세어 오지만 출력으로 청구된다
        val tokens = AiTokens(
            input = usage.path("promptTokenCount").asLong(0),
            output = usage.path("candidatesTokenCount").asLong(0) + usage.path("thoughtsTokenCount").asLong(0),
        )
        val model = json.path("modelVersion").asString("").ifBlank { this.model }
        fun failed(kind: AiFailureKind) = AiResult.Failure(kind, model = model, tokens = tokens)

        val candidate = json.path("candidates").path(0)
        if (candidate.isMissingNode) {
            val blocked = json.path("promptFeedback").path("blockReason").asString("").isNotBlank()
            return failed(if (blocked) AiFailureKind.REFUSED else AiFailureKind.BAD_SHAPE)
        }
        return when (candidate.path("finishReason").asString("")) {
            "", "STOP" -> AiHttp.success(text(candidate), model, tokens)
            "MAX_TOKENS", "CONTINUATION" -> failed(AiFailureKind.TRUNCATED)
            "MALFORMED_RESPONSE" -> failed(AiFailureKind.BAD_SHAPE)
            // SAFETY · RECITATION · PROHIBITED_CONTENT … — 내용 때문에 멈춘 이유는 계속 늘어난다
            else -> failed(AiFailureKind.REFUSED)
        }
    }

    private fun text(candidate: JsonNode): String = candidate.path("content").path("parts")
        .filterNot { it.path("thought").asBoolean(false) }
        .joinToString("") { it.path("text").asString("") }
}
