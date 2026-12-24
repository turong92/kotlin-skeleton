package dev.sumin.skeleton.ai.usage

import dev.sumin.skeleton.ai.AiRequest
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 하루 한도. 비우면 한도 없음(세기만 한다), 0 은 막음.
 *
 * @param zone 하루를 가르는 시간대. 비우면 `skeleton.time.default-zone` → `Asia/Seoul`
 * @param dailyCalls 앱 전체의 하루 호출 수
 * @param dailyTokens 앱 전체의 하루 토큰 수(입력 + 출력)
 * @param purposes 용도별 한도. 맵이 아니라 목록이다 — 맵의 키는 바인딩하며 `_` 가 지워지고 환경변수로는 `-` 를 적을 수 없어, 이름이 어긋난 한도가 소리 없이 없는 것이 된다
 */
@ConfigurationProperties("skeleton.ai-usage")
data class AiUsageProperties(
    val zone: String = "",
    val dailyCalls: Long? = null,
    val dailyTokens: Long? = null,
    val purposes: List<Purpose> = emptyList(),
) {
    data class Purpose(val name: String = "", val dailyCalls: Long? = null, val dailyTokens: Long? = null)

    init {
        requireNotNegative("skeleton.ai-usage", dailyCalls, dailyTokens)
        for (purpose in purposes) {
            require(AiRequest.PURPOSE.matches(purpose.name)) { "skeleton.ai-usage.purposes has '${purpose.name}', which no AiRequest.purpose can match." }
            require(purpose.dailyCalls != null || purpose.dailyTokens != null) {
                "skeleton.ai-usage.purposes '${purpose.name}' has neither daily-calls nor daily-tokens, so it would limit nothing (misspelled?)."
            }
            requireNotNegative("skeleton.ai-usage.purposes '${purpose.name}'", purpose.dailyCalls, purpose.dailyTokens)
        }
        val twice = purposes.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
        require(twice.isEmpty()) { "skeleton.ai-usage.purposes lists $twice more than once." }
    }

    /** 한도를 하나라도 적었는가 */
    val limited: Boolean
        get() = dailyCalls != null || dailyTokens != null || purposes.any { it.dailyCalls != null || it.dailyTokens != null }

    private fun requireNotNegative(where: String, calls: Long?, tokens: Long?) {
        require(calls == null || calls >= 0) { "$where: daily-calls must not be negative (0 blocks, empty means no limit)." }
        require(tokens == null || tokens >= 0) { "$where: daily-tokens must not be negative (0 blocks, empty means no limit)." }
    }
}
