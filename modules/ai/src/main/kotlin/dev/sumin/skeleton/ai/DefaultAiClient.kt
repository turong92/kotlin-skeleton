package dev.sumin.skeleton.ai

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * @param byPurpose 공급자를 따로 정한 용도. 나머지는 [default]
 * @param announceDefault 목록에 없는 용도가 [default] 로 갈 때 용도마다 한 번 로그를 남길지
 */
internal class DefaultAiClient(
    private val byPurpose: Map<String, AiProvider>,
    private val default: AiProvider?,
    private val announceDefault: Boolean,
    private val gate: AiCallGate,
    private val listeners: List<AiUsageListener>,
) : AiClient {
    private val log = LoggerFactory.getLogger(javaClass)
    private val announced = ConcurrentHashMap.newKeySet<String>()

    override fun available(purpose: String): Boolean = provider(purpose) != null

    /** 용도에 정한 공급자가 꺼져 있어도 [default] 로 넘기지 않는다 — 글이 다른 회사로 간다 */
    private fun provider(purpose: String): AiProvider? = (byPurpose[purpose] ?: default)?.takeIf { it.configured }

    override fun answer(request: AiRequest): AiResult {
        val provider = provider(request.purpose) ?: return AiResult.Failure(AiFailureKind.DISABLED)
        if (announceDefault && request.purpose !in byPurpose && announced.add(request.purpose)) {
            log.info("AI purpose {} is not listed in skeleton.ai.purposes - it goes to {} (skeleton.ai.provider).", request.purpose, provider.id)
        }
        refusal(request, provider)?.let { return AiResult.Failure(it) }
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

    /** 보내지 않을 까닭. 보내도 되면 `null` */
    private fun refusal(request: AiRequest, provider: AiProvider): AiFailureKind? = try {
        if (gate.allows(request, provider.id, provider.model)) null else AiFailureKind.LIMITED
    } catch (ex: Exception) {
        log.warn("AI call gate {} threw {} - not sent (purpose={})", gate.javaClass.name, ex.javaClass.name, request.purpose)
        AiFailureKind.INTERNAL
    }

    private fun report(request: AiRequest, provider: AiProvider, result: AiResult, duration: Duration) {
        val failure = result as? AiResult.Failure
        val call = AiCall(
            purpose = request.purpose,
            provider = provider.id,
            model = when (result) {
                is AiResult.Success -> result.model
                is AiResult.Failure -> result.model ?: provider.model
            },
            tokens = when (result) {
                is AiResult.Success -> result.tokens
                is AiResult.Failure -> result.tokens
            },
            maxOutputTokens = request.maxOutputTokens,
            failure = failure?.kind,
            connected = failure?.connected ?: true,
            duration = duration,
        )
        listeners.forEach { listener ->
            try {
                listener.onCall(call)
            } catch (ex: Exception) {
                log.warn("AI usage listener {} threw {} (purpose={})", listener.javaClass.name, ex.javaClass.name, request.purpose)
            }
        }
    }
}
