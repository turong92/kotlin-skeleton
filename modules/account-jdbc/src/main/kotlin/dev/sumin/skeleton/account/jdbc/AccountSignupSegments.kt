package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.common.dashboard.DashboardCohortMember
import dev.sumin.skeleton.common.dashboard.DashboardCohortSegments
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/**
 * 유입 흐름도의 왼쪽 열 — 퍼널 묶음의 계정마다 가입 출처(`account_signup_sources.source`). 줄 없는 계정은 맵에 없다(흐름도의 「출처 모름」).
 * `skeleton.account.signup-source.enabled=true` 일 때만 빈이 된다. 계정 id 는 1000 개씩 끊어 묻는다.
 */
class AccountSignupSegments(private val jdbc: NamedParameterJdbcTemplate) : DashboardCohortSegments {
    override val key = "account.signup-source"
    override val label = "Sign-up source"

    override fun segmentOf(cohort: List<DashboardCohortMember>): Map<String, String> {
        val out = HashMap<String, String>()
        cohort.map { it.accountId }.distinct().chunked(CHUNK).forEach { ids ->
            jdbc.query("select account_id, source from account_signup_sources where account_id in (:ids)", mapOf("ids" to ids)) { rs ->
                out[rs.getString("account_id")] = rs.getString("source")
            }
        }
        return out
    }

    private companion object {
        const val CHUNK = 1000
    }
}
