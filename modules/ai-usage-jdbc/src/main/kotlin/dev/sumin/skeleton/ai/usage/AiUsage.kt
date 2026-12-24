package dev.sumin.skeleton.ai.usage

import java.time.LocalDate

/** 쌓인 AI 사용량 읽기. 운영 화면 · 비용 계산은 앱 몫이다 */
interface AiUsage {
    /** [from] 부터 [to] 까지(둘 다 포함) 용도 · 회사 · 모델별 합. 날짜는 설정한 시간대의 것이다. 쓴 적이 없으면 빈 목록 */
    fun between(from: LocalDate, to: LocalDate): List<AiUsageSum>
}

/**
 * @param calls 보낸 횟수 — 실패한 것도 센다
 * @param unknownTokenCalls 그중 토큰을 모르는 횟수(시간 초과 · 연결 실패 등). 청구됐을 수 있으니 아래 합은 «적어도 이만큼»이다
 */
data class AiUsageSum(
    val purpose: String,
    val provider: String,
    val model: String,
    val calls: Long,
    val unknownTokenCalls: Long,
    val inputTokens: Long,
    val outputTokens: Long,
)
