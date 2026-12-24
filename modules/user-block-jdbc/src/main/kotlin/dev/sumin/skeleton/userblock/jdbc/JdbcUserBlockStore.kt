package dev.sumin.skeleton.userblock.jdbc

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.userblock.UserBlock
import dev.sumin.skeleton.userblock.UserBlockStore
import java.sql.ResultSet
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

class JdbcUserBlockStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val dialect: SqlDialect,
) : UserBlockStore {
    override fun insert(block: UserBlock): UserBlock {
        jdbc.update(
            dialect.insertIgnore("user_blocks", INSERT_COLUMNS, listOf("blocker_id", "blocked_author_id")),
            MapSqlParameterSource().addValue("id", block.id).addValue("blocker_id", block.blockerId)
                .addValue("blocked_account_id", block.blockedAccountId).addValue("blocked_author_id", block.blockedAuthorId)
                .addValue("created_at", dialect.instantParam(block.createdAt)),
        )
        // 졌으면 이긴 줄을 돌려준다. 그 사이 해제됐으면 방금 만든 모양 그대로 - 부른 쪽에는 차단이 된 뒤 풀린 것과 같다
        return find(block.blockerId, block.blockedAuthorId) ?: block
    }

    override fun find(blockerId: String, blockedAuthorId: String): UserBlock? =
        jdbc.query(
            "select * from user_blocks where blocker_id = :me and blocked_author_id = :author",
            mapOf("me" to blockerId, "author" to blockedAuthorId), ::block,
        ).firstOrNull()

    override fun page(blockerId: String, offset: Int, size: Int): List<UserBlock> =
        jdbc.query(
            "select * from user_blocks where blocker_id = :me order by id desc limit :size offset :offset",   // id 순서가 곧 만든 순서
            mapOf("me" to blockerId, "size" to size, "offset" to offset), ::block,
        )

    override fun count(blockerId: String): Long =
        jdbc.queryForObject("select count(*) from user_blocks where blocker_id = :me", mapOf("me" to blockerId), Long::class.java) ?: 0L

    override fun delete(blockerId: String, id: String) {
        jdbc.update("delete from user_blocks where id = :id and blocker_id = :me", mapOf("id" to id, "me" to blockerId))
    }

    override fun blockedAuthorIds(blockerId: String): Set<String> =
        jdbc.queryForList("select blocked_author_id from user_blocks where blocker_id = :me", mapOf("me" to blockerId), String::class.java).filterNotNull().toSet()

    override fun blockedAmong(blockerId: String, authorIds: Collection<String>): Set<String> {
        if (authorIds.isEmpty()) return emptySet()
        return jdbc.queryForList(
            "select blocked_author_id from user_blocks where blocker_id = :me and blocked_author_id in (:authors)",
            mapOf("me" to blockerId, "authors" to authorIds), String::class.java,
        ).filterNotNull().toSet()
    }

    override fun eraseAccount(accountId: String): Int =
        jdbc.update("delete from user_blocks where blocker_id = :id or blocked_account_id = :id", mapOf("id" to accountId))

    private fun block(rs: ResultSet, @Suppress("UNUSED_PARAMETER") row: Int) = UserBlock(
        id = rs.getString("id"),
        blockerId = rs.getString("blocker_id"),
        blockedAccountId = rs.getString("blocked_account_id"),
        blockedAuthorId = rs.getString("blocked_author_id"),
        createdAt = dialect.readInstant(rs, "created_at")!!,
    )

    private companion object {
        val INSERT_COLUMNS = listOf("id", "blocker_id", "blocked_account_id", "blocked_author_id", "created_at")
    }
}
