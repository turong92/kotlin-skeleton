package dev.sumin.skeleton.ai

import java.time.Duration
import tools.jackson.databind.node.ObjectNode

/**
 * AI 에게 한 번 묻고 JSON 객체 하나를 받는다. 실패는 예외가 아니라 [AiResult.Failure] 다.
 *
 * - **DB 트랜잭션 밖에서** 부른다 — 답이 올 때까지(수십 초) 부른 스레드를 붙잡으므로 안에서 부르면 연결도 같이 붙잡힌다.
 * - 스스로 다시 부르지 않는다(부를 때마다 돈이 든다). [AiResult.Failure.retryable] 을 보고 앱이 정한다.
 * - 답이 스키마 모양이라도 **값은 앱이 검사한다** (길이 · 범위 · 있는 id 인지).
 */
interface AiClient {
    /**
     * 이 용도([AiRequest.purpose])를 맡은 공급자가 켜져 있는가 — 거짓이면 [answer] 는 늘 [AiFailureKind.DISABLED] 다. 화면에서 버튼을 숨길 때 쓴다.
     * 상한([AiCallGate])은 보지 않는다.
     */
    fun available(purpose: String): Boolean

    fun answer(request: AiRequest): AiResult
}

/** 공급자 하나(어댑터 모듈이 낸다). 앱은 이것이 아니라 [AiClient] 를 주입받는다. */
interface AiProvider {
    /** `skeleton.ai.provider` 에 적는 이름 */
    val id: String

    /** 키가 있는가 */
    val configured: Boolean

    /** 설정한 모델. 답이 모델을 알려 주지 않을 때([AiCall.model])와 [AiCallGate] 에 쓴다 */
    val model: String

    /** [AiRequest.timeout] 이 있으면 지킨다. 실패는 [AiResult.Failure] 로 돌려준다. 다시 보내지 않고, 프롬프트 · 답 · 키 · 공급자 오류 본문을 로그에 남기지 않는다 */
    fun answer(request: AiRequest): AiResult
}

/**
 * 물어볼 것 하나.
 *
 * 앱이 쓴 지시는 [system] 에만, 사용자가 쓴 글은 [parts] 에만 넣는다 — 섞으면 사용자의 글이 지시로 먹힌다.
 *
 * @param purpose 무엇에 쓰는 호출인지의 고정 이름(`inquiry-reply`). 공급자 고르기 · 상한 · 사용량 훅이 이것으로 나눈다 — 사용자 id 나 글을 넣지 않는다
 * @param schema 답의 JSON Schema(맨 위는 `type: object`). 공급자가 저장해 둘 수 있으니 개인정보를 넣지 않는다
 * @param maxOutputTokens 답 길이 상한. 모델이 생각에 쓰는 토큰도 여기 들어가므로 넉넉히 준다 — 모자라면 [AiFailureKind.TRUNCATED]
 * @param temperature 비우면 모델 기본값. 받지 않는 공급자 · 모델에서는 무시된다
 * @param timeout 연결부터 답을 다 받을 때까지. 비우면 어댑터 설정. 설정보다 길어도 이 값을 쓴다 — 몰래 줄이면 이미 청구된 답을 버리게 된다
 */
class AiRequest(
    val purpose: String,
    val system: String,
    val parts: List<AiPart>,
    val schema: Map<String, Any?>,
    val maxOutputTokens: Int,
    val temperature: Double? = null,
    val timeout: Duration? = null,
) {
    init {
        require(PURPOSE.matches(purpose)) { "AiRequest.purpose must match ${PURPOSE.pattern}." }
        require(system.isNotBlank()) { "AiRequest.system must not be blank." }
        require(parts.isNotEmpty()) { "AiRequest.parts must not be empty." }
        require(maxOutputTokens > 0) { "AiRequest.maxOutputTokens must be positive." }
        require(timeout == null || timeout.isPositive) { "AiRequest.timeout must be positive." }
    }

    /** 글을 싣지 않는다 — 로그에 찍혀도 프롬프트가 새지 않게 */
    override fun toString(): String = "AiRequest(purpose=$purpose, parts=$parts, maxOutputTokens=$maxOutputTokens)"

    companion object {
        /** 용도 이름의 모양 — 설정에 용도를 적는 모듈이 기동할 때 같은 모양인지 본다 */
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
     * @param retryAfter 공급자가 알린 기다릴 시간(하루에서 자른다). 알리지 않으면 `null` — 앱이 점점 늘려 가며 기다린다
     * @param shouldRetry 공급자가 다시 보내라 · 말라고 밝힌 것. 밝혔으면 상태 코드보다 이것을 따른다
     * @param connected 거짓이면 연결조차 못 했다(DNS · 연결 거부 · 연결 시간 초과) — 청구될 리 없다. 확실하지 않으면 참
     */
    data class Failure(
        val kind: AiFailureKind,
        val status: Int? = null,
        val model: String? = null,
        val tokens: AiTokens = AiTokens.NONE,
        val retryAfter: Duration? = null,
        val shouldRetry: Boolean? = null,
        val connected: Boolean = true,
    ) : AiResult {
        /** 같은 요청을 다시 보내면 될 수도 있는가. 다시 보내면 돈이 또 든다 — 시간 초과 · 모양 깨짐은 첫 호출도 청구됐을 수 있다 */
        val retryable: Boolean
            get() = when (kind) {
                AiFailureKind.TIMEOUT, AiFailureKind.NETWORK, AiFailureKind.BAD_SHAPE -> true
                AiFailureKind.HTTP_STATUS -> shouldRetry ?: (status != null && (status == 408 || status == 409 || status == 429 || status >= 500))
                else -> false
            }
    }
}

enum class AiFailureKind {
    /** 어댑터가 없거나, 고르지 않았거나, 키가 비었다 — 아무 데도 보내지 않았다 */
    DISABLED,

    /** [AiCallGate] 가 허락하지 않았다(하루 상한 등) — 아무 데도 보내지 않았다 */
    LIMITED,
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

    /** 보내기 전이나 읽는 중에 우리 쪽 코드가 깨졌다. [AiCallGate] 가 던져 보내지 않은 것도 이것이다 */
    INTERNAL,
}

/**
 * 보내기 직전에 부른 스레드에서 한 번 묻는다 — 하루 상한을 여기에 끼운다. 빈은 하나만 낸다(없으면 늘 허락).
 *
 * 거짓이면 [AiFailureKind.LIMITED] 로 끝난다. **던져도 보내지 않는다** — 얼마나 썼는지 모르는 채 돈을 쓰지 않는다. 그때는 [AiFailureKind.INTERNAL] 이라 «한도를 다 썼다»와 갈린다.
 * 어느 쪽이든 공급자도 [AiUsageListener] 도 부르지 않는다.
 * 허락한 호출은 같은 스레드에서 [AiUsageListener] 로 끝을 알린다. 여기서 미리 잡아 둔 몫은 거기서 맞춘다.
 */
fun interface AiCallGate {
    /**
     * @param provider 보낼 공급자의 [AiProvider.id]
     * @param model 보낼 모델([AiProvider.model])
     */
    fun allows(request: AiRequest, provider: String, model: String): Boolean
}

/**
 * [AiCallGate] 를 지나 공급자를 부른 호출마다 한 번, 부른 스레드에서 답을 돌려주기 전에 불린다(실패도). 꺼져 있거나 문이 막은(던진 것 포함) 호출에는 불리지 않는다. 빈으로 내면 모두 불린다.
 * 사용량 표를 여기에 끼운다. 이미 보낸 뒤라 **호출을 막지 못한다**(던져도 답은 그대로 돌아간다) — 막는 것은 [AiCallGate].
 */
fun interface AiUsageListener {
    fun onCall(call: AiCall)
}

/**
 * @param model 답한 모델. 답을 못 받았으면 설정한 모델([AiProvider.model])
 * @param tokens 0 은 공짜가 아니라 «모름»이다 — `TIMEOUT` · `NETWORK` · `TOO_LARGE` · `BAD_SHAPE` 는 청구됐는데 알 수 없는 것일 수 있다
 * @param maxOutputTokens 요청의 답 길이 상한
 * @param failure 성공이면 `null`
 * @param connected 거짓이면 공급자에 닿지도 못했다 — 청구될 리 없다([AiResult.Failure.connected])
 */
data class AiCall(
    val purpose: String,
    val provider: String,
    val model: String,
    val tokens: AiTokens,
    val maxOutputTokens: Int,
    val failure: AiFailureKind?,
    val connected: Boolean,
    val duration: Duration,
)
