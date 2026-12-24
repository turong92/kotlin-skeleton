package dev.sumin.skeleton.userblock.jdbc

import dev.sumin.skeleton.common.author.AuthorAdoptionListener
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/**
 * 작성자 프로필을 켜기 전에 건 차단(공개 작성자 id 가 계정 id 이던 줄)을 그 계정의 첫 프로필로 옮긴다 - 안 옮기면 글의 공개 id 만 바뀌어 차단이 조용히 풀린다.
 * 켠 뒤에 건 차단은 프로필 id 를 가리키므로 건드리지 않는다.
 */
class JdbcUserBlockAuthorAdoption(private val jdbc: NamedParameterJdbcTemplate) : AuthorAdoptionListener {
    override val name: String = "user-block"

    override fun pendingAccounts(limit: Int, after: String?): List<String> =
        jdbc.queryForList(
            """
            select distinct blocked_account_id from user_blocks
            where blocked_author_id = blocked_account_id and blocked_account_id > :after
            order by blocked_account_id
            limit :limit
            """.trimIndent(),
            mapOf("limit" to limit, "after" to (after ?: "")),
            String::class.java,
        ).filterNotNull()

    override fun adopt(accountId: String, authorId: String): Int {
        if (accountId == authorId) return 0   // 옮길 곳이 제자리다 - 아래 delete 가 자기 줄을 지우지 않게
        val p = mapOf("account" to accountId, "author" to authorId)
        // 두 문장 사이에 누가 새 id 를 막 차단하면 유니크에 걸린다 - 지우기부터 한 번 더 하면 그 줄이 보인다
        return try { move(p) } catch (_: DuplicateKeyException) { move(p) }
    }

    private fun move(p: Map<String, String>): Int {
        // 새 id 도 이미 차단한 사람은 옛 줄을 버린다 (unique). distinct 파생 표는 MySQL 이 지우는 표를 하위 쿼리에서 읽게 하려고 (1093)
        jdbc.update(
            """
            delete from user_blocks where blocked_account_id = :account and blocked_author_id = :account
              and blocker_id in (select blocker_id from (select distinct blocker_id from user_blocks where blocked_account_id = :account and blocked_author_id = :author) already)
            """.trimIndent(),
            p,
        )
        return jdbc.update("update user_blocks set blocked_author_id = :author where blocked_account_id = :account and blocked_author_id = :account", p)
    }
}
