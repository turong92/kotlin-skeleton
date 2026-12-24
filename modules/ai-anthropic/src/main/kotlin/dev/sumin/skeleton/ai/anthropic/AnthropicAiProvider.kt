package dev.sumin.skeleton.ai.anthropic

import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiPart
import dev.sumin.skeleton.ai.AiProvider
import dev.sumin.skeleton.ai.AiRequest
import dev.sumin.skeleton.ai.AiResult
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.ai.provider.AiHttp
import java.util.Base64
import tools.jackson.databind.JsonNode

/**
 * Anthropic Messages API 의 구조화 출력(`output_config.format`)을 부른다.
 * [AiRequest.temperature] 는 보내지 않는다 — 이 API 버전은 온도를 400 으로 거절한다.
 */
class AnthropicAiProvider(private val properties: AnthropicAiProperties, private val http: AiHttp) : AiProvider {
    override val id = "anthropic"
    override val configured: Boolean get() = properties.apiKey.isNotBlank()
    override val model = properties.model.trim()

    private val url = "${properties.baseUrl.trim().trimEnd('/')}/v1/messages"

    override fun answer(request: AiRequest): AiResult =
        http.post(url, mapOf("x-api-key" to properties.apiKey.trim(), "anthropic-version" to API_VERSION), body(request), request.timeout, ::read)

    private fun body(request: AiRequest): Map<String, Any> = mapOf(
        "model" to model,
        "max_tokens" to request.maxOutputTokens,
        "system" to request.system,
        "messages" to listOf(mapOf("role" to "user", "content" to request.parts.map(::block))),
        "output_config" to buildMap {
            put("format", mapOf("type" to "json_schema", "schema" to request.schema))
            properties.effort.trim().takeIf { it.isNotEmpty() }?.let { put("effort", it) }
        },
    )

    private fun block(part: AiPart): Map<String, Any> = when (part) {
        is AiPart.Text -> mapOf("type" to "text", "text" to part.text)
        is AiPart.Image -> mapOf(
            "type" to "image",
            "source" to mapOf(
                "type" to "base64",
                "media_type" to part.mimeType,
                "data" to Base64.getEncoder().encodeToString(part.bytes),
            ),
        )
    }

    private fun read(json: JsonNode): AiResult {
        val usage = json.path("usage")
        val tokens = AiTokens(usage.path("input_tokens").asLong(0), usage.path("output_tokens").asLong(0))
        val model = json.path("model").asString("").ifBlank { this.model }
        fun failed(kind: AiFailureKind) = AiResult.Failure(kind, model = model, tokens = tokens)

        return when (json.path("stop_reason").asString("")) {
            "end_turn", "stop_sequence" -> AiHttp.success(text(json), model, tokens)
            "refusal" -> failed(AiFailureKind.REFUSED)
            "max_tokens", "model_context_window_exceeded", "server_timeout" -> failed(AiFailureKind.TRUNCATED)
            // schema_enforcement_failed 와 아직 모르는 이유 — 다 쓴 답이라고 볼 수 없다
            else -> failed(AiFailureKind.BAD_SHAPE)
        }
    }

    private fun text(json: JsonNode): String = json.path("content")
        .filter { it.path("type").asString("") == "text" }
        .joinToString("") { it.path("text").asString("") }

    private companion object {
        const val API_VERSION = "2026-10-21"
    }
}
