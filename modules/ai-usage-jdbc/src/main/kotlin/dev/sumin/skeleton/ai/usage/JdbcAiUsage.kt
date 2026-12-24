package dev.sumin.skeleton.ai.usage

import dev.sumin.skeleton.ai.AiCall
import dev.sumin.skeleton.ai.AiCallGate
import dev.sumin.skeleton.ai.AiRequest
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.ai.AiUsageListener
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/**
 * 보내기 전에 세고(문), 보낸 뒤 적는다(훅).
 *
 * - `ai_usage_limits` — 하루 · 범위(전체 `*` 또는 용도)마다 한 줄. 문이 **한 문장으로 확인하며 올려서** 서버가 여럿이어도 한도를 넘지 않는다.
 * - `ai_usage_daily` — 하루 · 용도 · 회사 · 모델마다 한 줄. 사람이 읽는 표.
 *
 * 모두 자기 트랜잭션(`REQUIRES_NEW`)이다 — 부른 쪽이 되돌려도 이미 나간 돈은 센 채로 남는다.
 * 줄을 잠그는 순서는 늘 전체 → 용도다(서로 기다리다 멈추지 않게).
 */
class JdbcAiUsage(
    private val jdbc: JdbcClient,
    transactions: PlatformTransactionManager,
    private val dialect: SqlDialect,
    private val properties: AiUsageProperties,
    private val zone: ZoneId,
    private val time: TimeProvider,
) : AiCallGate, AiUsageListener, AiUsage {
    private val log = LoggerFactory.getLogger(javaClass)
    private val own = TransactionTemplate(transactions).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED   // 앱 기본이 더 높으면 동시에 부른 멀쩡한 호출이 직렬화 오류로 막힌다
        timeout = TIMEOUT_SECONDS   // 멈춘 연결이 쥔 줄 하나가 모든 AI 호출을 세우지 않게
    }

    /** 문이 이 스레드의 호출을 센 날. 끝은 같은 스레드에서 알려 온다([AiCallGate]) — 자정을 사이에 두어도 같은 날에 적는다 */
    private val countedOn = ThreadLocal<LocalDate>()
    private val purposes = properties.purposes.associateBy { it.name }

    private class Limit(val scope: String, val calls: Long?, val tokens: Long?)

    override fun allows(request: AiRequest, provider: String, model: String): Boolean {
        val limits = listOf(
            Limit(TOTAL, properties.dailyCalls, properties.dailyTokens),
            purposes[request.purpose].let { Limit(request.purpose, it?.dailyCalls, it?.dailyTokens) },
        )
        countedOn.remove()
        val day = dayOf(time.now())
        val full = try {
            reserve(day, limits)
        } catch (e: Exception) {
            if (properties.limited) throw e   // 얼마나 썼는지 모르면 보내지 않는다
            log.warn("AI call for '{}' is sent uncounted: {}", request.purpose, e.javaClass.simpleName)
            return true
        }
        if (full == null) countedOn.set(day)
        if (full != null) log.info("AI call for '{}' was not sent: the daily limit of {} is used up", request.purpose, if (full.scope == TOTAL) "the app" else "this purpose")
        return full == null
    }

    override fun onCall(call: AiCall) {
        val counted = countedOn.get()
        countedOn.remove()
        val day = counted ?: dayOf(time.now().minus(call.duration))   // 자정을 넘겨 끝난 호출은 보낸 날의 것
        val scopes = listOf(TOTAL, call.purpose)
        if (!call.connected && counted != null) giveBack(day, scopes)
        val provider = call.provider.take(PROVIDER_LENGTH)
        val model = call.model.take(MODEL_LENGTH)
        insertDaily(day, call.purpose, provider, model)
        own.executeWithoutResult {
            jdbc.sql(
                """
                update ai_usage_daily
                set calls = calls + 1, unknown_token_calls = unknown_token_calls + :unknown,
                    input_tokens = input_tokens + :input, output_tokens = output_tokens + :output
                where day = :day and purpose = :purpose and provider = :provider and model = :model
                """,
            )
                .param("unknown", if (call.connected && call.tokens == AiTokens.NONE) 1 else 0)
                .param("input", call.tokens.input)
                .param("output", call.tokens.output)
                .param("day", day).param("purpose", call.purpose).param("provider", provider).param("model", model)
                .update()
        }
        if (call.tokens == AiTokens.NONE) return
        scopes.forEach { insertScope(day, it) }
        own.executeWithoutResult {
            for (scope in scopes) {
                jdbc.sql("update ai_usage_limits set tokens = tokens + :tokens where day = :day and scope = :scope")
                    .param("tokens", call.tokens.input + call.tokens.output).param("day", day).param("scope", scope).update()
            }
        }
    }

    override fun between(from: LocalDate, to: LocalDate): List<AiUsageSum> {
        require(!from.isAfter(to)) { "from must not be after to." }
        return jdbc.sql(
            """
            select purpose, provider, model, sum(calls) as calls, sum(unknown_token_calls) as unknown_token_calls,
                   sum(input_tokens) as input_tokens, sum(output_tokens) as output_tokens
            from ai_usage_daily
            where day between :from and :to
            group by purpose, provider, model
            order by purpose, provider, model
            """,
        ).param("from", from).param("to", to).query { rs, _ ->
            AiUsageSum(
                purpose = rs.getString("purpose"),
                provider = rs.getString("provider"),
                model = rs.getString("model"),
                calls = rs.getLong("calls"),
                unknownTokenCalls = rs.getLong("unknown_token_calls"),
                inputTokens = rs.getLong("input_tokens"),
                outputTokens = rs.getLong("output_tokens"),
            )
        }.list()
    }

    /** 다 찬 한도. 모두 비어 있어 한 번을 셌으면 `null` — 하나라도 차면 아무것도 세지 않는다 */
    private fun reserve(day: LocalDate, limits: List<Limit>): Limit? {
        limits.forEach { insertScope(day, it.scope) }
        return own.execute<Limit?> { status ->
            limits.firstOrNull { !countIfUnder(day, it) }?.also { status.setRollbackOnly() }
        }
    }

    /** 공급자에 닿지도 못한 호출은 돈이 들지 않았다 — 한도에서 뺀다. 안 빼면 장애가 끝난 뒤에도 자정까지 막힌다 */
    private fun giveBack(day: LocalDate, scopes: List<String>) = own.executeWithoutResult {
        for (scope in scopes) {
            jdbc.sql("update ai_usage_limits set calls = calls - 1 where day = :day and scope = :scope and calls > 0")
                .param("day", day).param("scope", scope).update()
        }
    }

    private fun countIfUnder(day: LocalDate, limit: Limit): Boolean {
        val under = listOfNotNull(limit.calls?.let { "and calls < :maxCalls" }, limit.tokens?.let { "and tokens < :maxTokens" })
        var update = jdbc.sql("update ai_usage_limits set calls = calls + 1 where day = :day and scope = :scope ${under.joinToString(" ")}")
            .param("day", day).param("scope", limit.scope)
        limit.calls?.let { update = update.param("maxCalls", it) }
        limit.tokens?.let { update = update.param("maxTokens", it) }
        return update.update() == 1
    }

    /** 줄마다 따로 끝낸다 — MySQL 의 insert-ignore 가 쥔 잠금을 다음 줄까지 들고 가면 서로 기다리다 죽는다 */
    private fun insertScope(day: LocalDate, scope: String) {
        val sql = dialect.insertIgnore("ai_usage_limits", listOf("day", "scope", "calls", "tokens"), listOf("day", "scope"))
        own.executeWithoutResult { jdbc.sql(sql).param("day", day).param("scope", scope).param("calls", 0L).param("tokens", 0L).update() }
    }

    private fun insertDaily(day: LocalDate, purpose: String, provider: String, model: String) {
        val counts = listOf("calls", "unknown_token_calls", "input_tokens", "output_tokens")
        val key = listOf("day", "purpose", "provider", "model")
        val sql = dialect.insertIgnore("ai_usage_daily", key + counts, key)
        own.executeWithoutResult {
            jdbc.sql(sql).param("day", day).param("purpose", purpose).param("provider", provider).param("model", model)
                .params(counts.associateWith { 0L }).update()
        }
    }

    private fun dayOf(at: Instant): LocalDate = LocalDate.ofInstant(at, zone)

    private companion object {
        /** 앱 전체. `AiRequest.purpose` 가 될 수 없는 글자라 용도와 겹치지 않는다 */
        const val TOTAL = "*"
        const val TIMEOUT_SECONDS = 5

        // 칼럼 길이. 용도는 AiRequest 가 64자로 막는다
        const val PROVIDER_LENGTH = 64
        const val MODEL_LENGTH = 128
    }
}
