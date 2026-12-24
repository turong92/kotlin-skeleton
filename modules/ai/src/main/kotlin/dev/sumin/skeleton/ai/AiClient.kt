package dev.sumin.skeleton.ai

import java.time.Duration
import org.slf4j.LoggerFactory
import tools.jackson.databind.node.ObjectNode

/**
 * AI 에게 한 번 묻고 JSON 객체 하나를 받는다. 실패는 예외가 아니라 [AiResult.Failure] 다.
 *
 * - **DB 트랜잭션 밖에서** 부른다 — 답이 올 때까지(수십 초) 부른 스레드를 붙잡으므로 안에서 부르면 연결도 같이 붙잡힌다.
 * - 스스로 다시 부르지 않는다(부를 때마다 돈이 든다). [AiResult.Failure.retryable] 을 보고 앱이 정한다.
 * - 답이 스키마 모양이라도 **값은 앱이 검사한다** (길이 · 범위 · 있는 id 인지).
 */
interface AiClient {
    /** 지금 부를 수 있는가 — 거짓이면 [answer] 는 늘 [AiFailureKind.DISABLED] 다. 화면에서 버튼을 숨길 때 쓴다 */
    val available: Boolean

    fun answer(request: AiRequest): AiResult
}

/** 공급자 하나(어댑터 모듈이 낸다). 앱은 이것이 아니라 [AiClient] 를 주입받는다. */
interface AiProvider {
    /** `skeleton.ai.provider` 에 적는 이름 */
    val id: String

    /** 키가 있는가 */
    val configured: Boolean

    /** 실패는 [AiResult.Failure] 로 돌려준다. 다시 보내지 않고, 프롬프트 · 답 · 키 · 공급자 오류 본문을 로그에 남기지 않는다 */
    fun answer(request: AiRequest): AiResult
}

/**
 * 물어볼 것 하나.
 *
 * 앱이 쓴 지시는 [system] 에만, 사용자가 쓴 글은 [parts] 에만 넣는다 — 섞으면 사용자의 글이 지시로 먹힌다.
 *
 * @param purpose 무엇에 쓰는 호출인지의 고정 이름(`inquiry-reply`). 사용량 훅이 이것으로 나눈다 — 사용자 id 나 글을 넣지 않는다
 * @param schema 답의 JSON Schema(맨 위는 `type: object`). 공급자가 저장해 둘 수 있으니 개인정보를 넣지 않는다
 * @param maxOutputTokens 답 길이 상한. 모델이 생각에 쓰는 토큰도 여기 들어가므로 넉넉히 준다 — 모자라면 [AiFailureKind.TRUNCATED]
 * @param temperature 비우면 모델 기본값. 받지 않는 공급자 · 모델에서는 무시된다
 */
class AiRequest(
    val purpose: String,
    val system: String,
    val parts: List<AiPart>,
    val schema: Map<String, Any?>,
    val maxOutputTokens: Int,
    val temperature: Double? = null,
) {
    init {
        require(PURPOSE.matches(purpose)) { "AiRequest.purpose must match ${PURPOSE.pattern}." }
        require(system.isNotBlank()) { "AiRequest.system must not be blank." }
        require(parts.isNotEmpty()) { "AiRequest.parts must not be empty." }
        require(maxOutputTokens > 0) { "AiRequest.maxOutputTokens must be positive." }
    }

    /** 글을 싣지 않는다 — 로그에 찍혀도 프롬프트가 새지 않게 */
    override fun toString(): String = "AiRequest(purpose=$purpose, parts=$parts, maxOutputTokens=$maxOutputTokens)"

    private companion object {
        val PURPOSE = Regex("[a-z0-9][a-z0-9._-]{0,63}")
    }
}

sealed interface AiPart {
    class Text(val text: String) : AiPart {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    class Image(val mimeType: String, val bytes: ByteArray) : AiPart {
        init {
            require(mimeType.startsWith("image/")) { "AiPart.Image.mimeType must be image/*." }
        }

        override fun toString(): String = "Image($mimeType, ${bytes.size} bytes)"
    }
}

data class AiTokens(val input: Long = 0, val output: Long = 0) {
    companion object {
        val NONE = AiTokens()
    }
}

sealed interface AiResult {
    /** @param model 공급자가 답했다고 알린 모델 */
    class Success(val json: ObjectNode, val model: String, val tokens: AiTokens) : AiResult {
        override fun toString(): String = "Success(model=$model, tokens=$tokens)"
    }

    /**
     * @param status [AiFailureKind.HTTP_STATUS] 일 때의 상태 코드
     * @param tokens 답은 왔지만 못 쓰게 된 경우 이미 청구된 토큰
     */
    data class Failure(
        val kind: AiFailureKind,
        val status: Int? = null,
        val model: String? = null,
        val tokens: AiTokens = AiTokens.NONE,
    ) : AiResult {
        /** 같은 요청을 다시 보내면 될 수도 있는가. 다시 보내면 돈이 또 든다 — 시간 초과 · 모양 깨짐은 첫 호출도 청구됐을 수 있다 */
        val retryable: Boolean
            get() = when (kind) {
                AiFailureKind.TIMEOUT, AiFailureKind.NETWORK, AiFailureKind.BAD_SHAPE -> true
                AiFailureKind.HTTP_STATUS -> status != null && (status == 408 || status == 409 || status == 429 || status >= 500)
                else -> false
            }
    }
}

enum class AiFailureKind {
    /** 어댑터가 없거나, 고르지 않았거나, 키가 비었다 — 아무 데도 보내지 않았다 */
    DISABLED,
    TIMEOUT,

    /** 연결하지 못했거나 답이 오기 전에 끊겼다 */
    NETWORK,

    /** 공급자가 200 대가 아닌 상태로 답했다 */
    HTTP_STATUS,

    /** 공급자가 내용 때문에 답하지 않았다 */
    REFUSED,

    /** 답 길이 상한에서 끊겼다 */
    TRUNCATED,

    /** JSON 객체로 읽을 수 없다 */
    BAD_SHAPE,

    /** 답이 응답 크기 상한을 넘었다 */
    TOO_LARGE,

    /** 보내기 전이나 읽는 중에 우리 쪽 코드가 깨졌다 */
    INTERNAL,
}

/**
 * 실제로 보낸 호출마다 한 번, 부른 스레드에서 답을 돌려주기 전에 불린다(실패도, 꺼짐은 빼고). 빈으로 내면 모두 불린다.
 * 던져도 답은 그대로 돌아간다. 하루 상한 · 사용량 표를 여기에 끼운다.
 */
fun interface AiUsageListener {
    fun onCall(call: AiCall)
}

/** @param failure 성공이면 `null` */
data class AiCall(
    val purpose: String,
    val provider: String,
    val model: String?,
    val tokens: AiTokens,
    val failure: AiFailureKind?,
    val duration: Duration,
)

internal class DefaultAiClient(
    private val provider: AiProvider?,
    private val listeners: List<AiUsageListener>,
) : AiClient {
    private val log = LoggerFactory.getLogger(javaClass)

    override val available: Boolean get() = provider?.configured == true

    override fun answer(request: AiRequest): AiResult {
        val provider = provider?.takeIf { it.configured } ?: return AiResult.Failure(AiFailureKind.DISABLED)
        val startedAt = System.nanoTime()
        val result = try {
            provider.answer(request)
        } catch (ex: Exception) {
            // 예외 메시지에는 글이 섞일 수 있다 — 종류만 남긴다
            log.warn("AI provider {} threw {} (purpose={})", provider.id, ex.javaClass.name, request.purpose)
            AiResult.Failure(AiFailureKind.INTERNAL)
        }
        report(request, provider, result, Duration.ofNanos(System.nanoTime() - startedAt))
        return result
    }

    private fun report(request: AiRequest, provider: AiProvider, result: AiResult, duration: Duration) {
        val call = when (result) {
            is AiResult.Success -> AiCall(request.purpose, provider.id, result.model, result.tokens, null, duration)
            is AiResult.Failure -> AiCall(request.purpose, provider.id, result.model, result.tokens, result.kind, duration)
        }
        listeners.forEach { listener ->
            try {
                listener.onCall(call)
            } catch (ex: Exception) {
                log.warn("AI usage listener {} threw {} (purpose={})", listener.javaClass.name, ex.javaClass.name, request.purpose)
            }
        }
    }
}
