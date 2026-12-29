package dev.sumin.skeleton.follow.jdbc

import dev.sumin.skeleton.follow.Follow
import dev.sumin.skeleton.follow.FollowCursor
import dev.sumin.skeleton.follow.FollowStore
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/** 자기 트랜잭션을 열지 않는다 - [removeTarget] 말고는 모두 한 문장이다. 부른 쪽 트랜잭션이 있으면 거기에 든다 */
class JdbcFollowStore(private val jdbc: NamedParameterJdbcTemplate, private val dialect: SqlDialect) : FollowStore {
    override fun insert(follow: Follow) {
        jdbc.update(
            dialect.insertIgnore("follows", COLUMNS, KEY),
            MapSqlParameterSource(row(follow.accountId, follow.kind, follow.targetId))
                .addValue("alert_on", follow.alert).addValue("created_at", dialect.instantParam(follow.createdAt)),
        )
    }

    override fun find(accountId: String, kind: String, targetIds: Collection<String>): Map<String, Follow> {
        if (targetIds.isEmpty()) return emptyMap()
        return jdbc.query(
            "select $SELECTED from follows where account_id = :account_id and kind = :kind and target_id in (:ids)",
            mapOf("account_id" to accountId, "kind" to kind, "ids" to targetIds),
        ) { rs, _ -> read(rs) }.associateBy { it.targetId }
    }

    override fun setAlert(accountId: String, kind: String, targetId: String, on: Boolean) {
        jdbc.update("update follows set alert_on = :on where $ONE", row(accountId, kind, targetId) + ("on" to on))
    }

    override fun delete(accountId: String, kind: String, targetId: String) {
        jdbc.update("delete from follows where $ONE", row(accountId, kind, targetId))
    }

    override fun countOf(accountId: String): Long =
        jdbc.queryForObject("select count(*) from follows where account_id = :account_id", mapOf("account_id" to accountId), Long::class.java) ?: 0L

    override fun page(accountId: String, kind: String, after: FollowCursor?, limit: Int): List<Follow> {
        val params = MapSqlParameterSource(mapOf("account_id" to accountId, "kind" to kind, "limit" to limit))
        val older = if (after == null) "" else {
            params.addValue("at", dialect.instantParam(after.createdAt)).addValue("id", after.targetId)
            " and (created_at < :at or (created_at = :at and target_id < :id))"
        }
        return jdbc.query(
            "select $SELECTED from follows where account_id = :account_id and kind = :kind$older order by created_at desc, target_id desc limit :limit",
            params,
        ) { rs, _ -> read(rs) }
    }

    override fun followers(kind: String, targetIds: Collection<String>): Map<String, Long> {
        if (targetIds.isEmpty()) return emptyMap()
        return jdbc.query(
            "select target_id, count(*) as followers from follows where kind = :kind and target_id in (:ids) group by target_id",
            mapOf("kind" to kind, "ids" to targetIds),
        ) { rs, _ -> rs.getString("target_id") to rs.getLong("followers") }.toMap()
    }

    override fun alertAudience(kind: String, targetId: String, afterAccountId: String?, limit: Int): List<String> =
        jdbc.queryForList(
            "select account_id from follows where kind = :kind and target_id = :target_id and alert_on = true and account_id > :after order by account_id limit :limit",
            mapOf("kind" to kind, "target_id" to targetId, "after" to (afterAccountId ?: ""), "limit" to limit),   // id 는 비지 않으므로 '' 다음이 처음이다
            String::class.java,
        ).filterNotNull()

    /**
     * 계정 id 를 잠그지 않고 묶음으로 읽어 기본 키로, 계정 id 순서로 지운다. 조건으로 한 번에 지우면 색인부터 잠가
     * 취소 · 알림 · 탈퇴(기본 키부터)와 물릴 수 있고, MySQL 은 이웃 대상의 간격까지 커밋 때까지 잠근다.
     * 도중에 실패하면 다시 부르면 된다.
     */
    override fun removeTarget(kind: String, targetId: String) {
        var after = ""
        do {
            val accounts = followersAfter(kind, targetId, after)
            if (accounts.isEmpty()) return
            jdbc.batchUpdate("delete from follows where $ONE", accounts.map { MapSqlParameterSource(row(it, kind, targetId)) }.toTypedArray())
            after = accounts.last()
        } while (accounts.size == BATCH)
    }

    /** 알림을 켠 줄과 끈 줄을 따로 읽어 합친다 - 색인에서 alert_on 이 account_id 앞이라 한 번에 읽으면 묶음마다 모두 정렬한다 */
    private fun followersAfter(kind: String, targetId: String, after: String): List<String> {
        val branch = { on: Boolean ->
            "(select account_id from follows where kind = :kind and target_id = :target_id and alert_on = $on and account_id > :after order by account_id limit $BATCH)"
        }
        return jdbc.queryForList(
            "${branch(true)} union all ${branch(false)} order by account_id limit $BATCH",
            mapOf("kind" to kind, "target_id" to targetId, "after" to after),
            String::class.java,
        ).filterNotNull()
    }

    override fun eraseAccount(accountId: String) {
        jdbc.update("delete from follows where account_id = :account_id", mapOf("account_id" to accountId))
    }

    private fun row(accountId: String, kind: String, targetId: String) = mapOf("account_id" to accountId, "kind" to kind, "target_id" to targetId)

    private fun read(rs: ResultSet) = Follow(
        rs.getString("account_id"), rs.getString("kind"), rs.getString("target_id"), rs.getBoolean("alert_on"), dialect.readInstant(rs, "created_at")!!,
    )

    private companion object {
        val KEY = listOf("account_id", "kind", "target_id")
        val COLUMNS = KEY + listOf("alert_on", "created_at")
        val SELECTED = COLUMNS.joinToString()
        const val BATCH = 500
        const val ONE = "account_id = :account_id and kind = :kind and target_id = :target_id"
    }
}
