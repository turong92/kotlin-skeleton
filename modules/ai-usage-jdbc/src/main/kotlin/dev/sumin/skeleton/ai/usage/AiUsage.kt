package dev.sumin.skeleton.ai.usage

import java.time.LocalDate

/** 쌓인 AI 사용량 읽기. 운영 화면 · 비용 계산은 앱 몫이다 */
interface AiUsage {
    /** [from] 부터 [to] 까지(둘 다 포함) 용도 · 회사 · 모델별 합. 날짜는 설정한 시간대의 것이다. 쓴 적이 없으면 빈 목록 */
    fun between(from: LocalDate, to: LocalDate): List<AiUsageSum>
}

/**
 * @param model 답한 모델. 답을 못 받은 실패는 설정한 모델이라, 별칭을 설정했으면 같은 모델이 두 줄로 갈릴 수 있다
 * @param calls 부른 횟수 — 실패한 것도, 공급자에 닿지 못한 것도 센다
 * @param unknownTokenCalls 그중 토큰을 모르는 횟수(시간 초과 · 답 도중 끊김 등. 닿지도 못한 것은 뺀다). 청구됐을 수 있으니 아래 합은 «적어도 이만큼»이다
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
