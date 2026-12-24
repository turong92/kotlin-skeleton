package dev.sumin.skeleton.ai.provider

import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiResult
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.http.ExternalHttpClientCustomizer
import dev.sumin.skeleton.common.http.ExternalHttpErrorContext
import dev.sumin.skeleton.common.http.ExternalHttpException
import dev.sumin.skeleton.common.http.ExternalHttpNetworkException
import dev.sumin.skeleton.common.http.ExternalHttpTimeoutException
import io.netty.channel.ChannelOption
import java.net.ConnectException
import java.net.URI
import java.net.UnknownHostException
import java.time.Duration
import org.slf4j.LoggerFactory
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferLimitException
import org.springframework.http.HttpHeaders
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.util.unit.DataSize
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

/**
 * 어댑터가 공급자에게 JSON 을 한 번 보내고 답을 [AiResult] 로 바꾸는 곳 — 보내고 받다 난 예외는 여기서 이름 붙은 실패가 된다.
 * 요청을 JSON 으로 쓰다가, 또는 `read` 가 던진 예외는 그대로 나가고 `AiClient` 가 `INTERNAL` 로 받는다.
 * [clientName] 에 걸린 [AiHttpClientCustomizer] 와 짝으로 쓴다.
 *
 * @param timeout 요청이 시간 상한을 주지 않았을 때 쓰는 값
 */
class AiHttp(
    private val http: ExternalHttpClient,
    private val clientName: String,
    private val timeout: Duration,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    init {
        require(timeout.isPositive) { "$clientName timeout must be positive." }
    }

    /**
     * @param timeout 요청의 시간 상한(`AiRequest.timeout`). `null` 이면 어댑터 설정
     * @param read 200 대의 답 → 결과. 답 글은 [success] 로 넘긴다
     */
    fun post(url: String, headers: Map<String, String>, body: Any, timeout: Duration? = null, read: (JsonNode) -> AiResult): AiResult {
        // 바이트로 보내고 바이트로 받는다 — 객체 · 문자열로 넘기면 스프링 코덱이 DEBUG 로그에 본문을 찍는다
        val payload = MAPPER.writeValueAsBytes(body)
        val reply = try {
            http.postResponse(clientName, url, payload, ByteArray::class.java) {
                header("Content-Type", "application/json")
                header("Accept", "application/json")
                headers.forEach { (name, value) -> header(name, value) }
                timeout(timeout ?: this@AiHttp.timeout)
                errorMapper { StatusException(it) }
            }.block()
        } catch (ex: Exception) {
            return failure(ex)
        } ?: return AiResult.Failure(AiFailureKind.BAD_SHAPE)
        if (reply.statusCode !in 200..299) return statusFailure(reply.statusCode, reply.headers)
        val json = try {
            MAPPER.readTree(reply.body)
        } catch (_: JacksonException) {
            return AiResult.Failure(AiFailureKind.BAD_SHAPE)
        }
        return read(json)
    }

    private fun failure(ex: Exception): AiResult.Failure {
        val causes = generateSequence<Throwable>(ex) { it.cause }.take(8).toList()
        causes.firstNotNullOfOrNull { it as? StatusException }?.let { return it.failure }
        val kind = when {
            causes.any { it is DataBufferLimitException } -> AiFailureKind.TOO_LARGE
            causes.any { it is ExternalHttpTimeoutException } -> AiFailureKind.TIMEOUT
            causes.any { it is ExternalHttpNetworkException || it is java.io.IOException } -> AiFailureKind.NETWORK
            else -> AiFailureKind.INTERNAL
        }
        // 이름만으로는 DNS · 인증서 · 연결 거부 · 설정 실수를 못 가린다. 메시지에는 주소 · 글 · 키가 섞일 수 있어 클래스 이름만 남긴다
        if (kind == AiFailureKind.NETWORK || kind == AiFailureKind.INTERNAL) {
            log.warn("AI call {} failed as {}: {}", clientName, kind, causes.joinToString(" <- ") { it.javaClass.name })
        }
        // netty 의 연결 시간 초과도 ConnectException 이다. 연결은 호출마다 새로 여니 이것이 보이면 아무것도 보내지 않은 것이다
        return AiResult.Failure(kind, connected = causes.none { it is ConnectException || it is UnknownHostException })
    }

    /** 상태 코드와 다시 부를지의 신호만 나른다 */
    private class StatusException(context: ExternalHttpErrorContext) : ExternalHttpException(
        message = "AI provider returned HTTP ${context.upstreamStatus}",
        clientName = context.clientName,
        method = context.method,
        uri = context.uri,
        upstreamStatus = context.upstreamStatus,
        retryable = false,
        errorCode = PlatformErrorCode.EXTERNAL_SERVICE_ERROR,
    ) {
        val failure = statusFailure(context.upstreamStatus, context.upstreamHeaders)
    }

    companion object {
        internal const val RETRY_AFTER = "retry-after"
        internal const val SHOULD_RETRY = "x-should-retry"

        private val MAX_RETRY_AFTER = Duration.ofDays(1)

        /** `retry-after` 는 초만 읽는다. 날짜 꼴 · 음수 · 글자는 없는 것으로 보고, 하루를 넘으면 하루로 자른다 */
        private fun statusFailure(status: Int, headers: HttpHeaders) = AiResult.Failure(
            AiFailureKind.HTTP_STATUS,
            status = status,
            retryAfter = headers.getFirst(RETRY_AFTER)?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
                ?.let { minOf(Duration.ofSeconds(it), MAX_RETRY_AFTER) },
            shouldRetry = headers.getFirst(SHOULD_RETRY)?.trim()?.lowercase()?.toBooleanStrictOrNull(),
        )

        /** 키와 사용자의 글이 평문으로 나가지 않게 — http 는 이 컴퓨터(시험용 가짜 서버)로만 열어 둔다 */
        fun requireSecure(setting: String, url: String) {
            val uri = runCatching { URI.create(url.trim()) }.getOrNull()
            require(uri != null && (uri.scheme.equals("https", true) || (uri.scheme.equals("http", true) && uri.host in LOOPBACK))) {
                "$setting must be an https URL (http is allowed for localhost only)."
            }
        }

        private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")

        // 답 뒤에 딴 글이 붙은 것도 모양 깨짐이다
        private val MAPPER = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build()

        /** 모델이 쓴 글을 JSON 객체로 읽는다. 객체가 아니면 이미 청구된 토큰을 실은 [AiFailureKind.BAD_SHAPE] */
        fun success(text: String, model: String, tokens: AiTokens): AiResult {
            val json = try {
                MAPPER.readTree(text)
            } catch (_: JacksonException) {
                null
            }
            return if (json is ObjectNode) AiResult.Success(json, model, tokens)
            else AiResult.Failure(AiFailureKind.BAD_SHAPE, model = model, tokens = tokens)
        }
    }
}

/**
 * [clientName] 클라이언트를 AI 호출에 맞춘다 — 공용 기본값(응답 5초 · 전역 크기 상한)은 AI 답에 안 맞는다.
 *
 * - 연결을 새로 열고 **끊겨도 다시 보내지 않는다**. reactor-netty 기본은 끊긴 연결에서 한 번 더 보내는데, 그러면 돈이 두 번 든다
 * - 오류 상태의 본문은 받지 않고 연결을 끊는다. 공급자 오류 본문에는 보낸 글이 섞여 있을 수 있고, 늘어지면 상태 대신 시간 초과가 된다
 * - 답을 기다리는 시간은 여기서 정하지 않는다. 호출마다 [AiHttp] 가 전체 시간으로 끊는다
 */
class AiHttpClientCustomizer(
    private val clientName: String,
    private val maxResponseSize: DataSize,
) : ExternalHttpClientCustomizer {
    init {
        // 코덱은 음수를 "무제한"으로 읽는다
        require(maxResponseSize.toBytes() in 1..Int.MAX_VALUE) { "$clientName max-response-size must be between 1B and 2GB." }
    }

    override fun customize(clientName: String, builder: WebClient.Builder) {
        if (clientName != this.clientName) return
        val client = HttpClient.create(ConnectionProvider.newConnection())
            .disableRetry(true)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
        builder.clientConnector(ReactorClientHttpConnector(client))
            .codecs { it.defaultCodecs().maxInMemorySize(maxResponseSize.toBytes().toInt()) }
            .filter { request, next ->
                next.exchange(request).flatMap { response ->
                    if (response.statusCode().is2xxSuccessful) Mono.just(response)
                    // take(0) 은 구독조차 하지 않아 연결이 남는다 — false 여야 구독하고 곧바로 취소한다
                    else response.bodyToFlux(DataBuffer::class.java).take(0, false).then(Mono.fromSupplier { withoutBody(response) })
                }
            }
    }

    private fun withoutBody(response: ClientResponse): ClientResponse {
        val from = response.headers().asHttpHeaders()
        return ClientResponse.create(response.statusCode())
            .headers { to -> listOf(AiHttp.RETRY_AFTER, AiHttp.SHOULD_RETRY).forEach { name -> from.getFirst(name)?.let { to.set(name, it) } } }
            .body("{}")
            .build()
    }
}
