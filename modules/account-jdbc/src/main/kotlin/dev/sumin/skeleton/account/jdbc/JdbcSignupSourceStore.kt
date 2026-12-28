package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.account.SignupSource
import dev.sumin.skeleton.account.SignupSourceStore
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.time.Instant
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/**
 * 가입 출처 표 `account_signup_sources` — 계정당 한 줄. 이미 있으면 처음 값을 지킨다(`insertIgnore`, 첫 접촉).
 * 넣었는지는 먼저 읽고 넣은 행 수로 판정한다(MySQL 의 `on duplicate key update` 는 이미 있는 줄에도 1 을 돌려줄 수 있다 — [JdbcTestAccountMarks] 와 같은 받침).
 */
class JdbcSignupSourceStore(private val jdbc: NamedParameterJdbcTemplate, private val dialect: SqlDialect) : SignupSourceStore {
    private val insert = dialect.insertIgnore("account_signup_sources", listOf("account_id", "source", "medium", "campaign", "referrer_host", "created_at"), listOf("account_id"))

    override fun saveIfAbsent(accountId: String, source: SignupSource, at: Instant): Boolean {
        if (find(accountId) != null) return false
        val params = mapOf(
            "account_id" to accountId, "source" to source.source, "medium" to source.medium, "campaign" to source.campaign,
            "referrer_host" to source.referrerHost, "created_at" to dialect.instantParam(at),
        )
        return jdbc.update(insert, params) == 1
    }

    override fun find(accountId: String): SignupSource? =
        jdbc.query("select source, medium, campaign, referrer_host from account_signup_sources where account_id = :id", mapOf("id" to accountId)) { rs, _ ->
            SignupSource(rs.getString("source"), rs.getString("medium"), rs.getString("campaign"), rs.getString("referrer_host"))
        }.firstOrNull()
}

/** 계정을 지울 때(ERASED — 계정 줄은 남는다) 그 계정의 가입 출처 줄을 지운다. 멱등. 스위치와 상관없이 등록된다 — 켰다가 끈 앱의 남은 줄도 지운다 */
class SignupSourceErasureListener(private val jdbc: NamedParameterJdbcTemplate) : AccountErasureListener {
    override val name: String = "account-jdbc.signup-source"

    override fun erase(request: ErasureRequest) {
        jdbc.update("delete from account_signup_sources where account_id = :a", mapOf("a" to request.accountId))
    }
}
