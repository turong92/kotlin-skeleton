package dev.sumin.skeleton.tagging.jdbc

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.tagging.TagStore
import java.time.Instant
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

class JdbcTagStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val transaction: TransactionTemplate,
    private val dialect: SqlDialect,
) : TagStore {
    /**
     * 대상마다 한 줄(`content_tag_targets`)을 잡고 바꾼다 - 앱이 자기 줄을 잠갔는지에 기대지 않는다. 잠근 뒤에는 읽지 않는다:
     * MySQL(REPEATABLE READ)은 부른 쪽 트랜잭션이 먼저 읽어 둔 옛 모습을 보여 줄 수 있지만, 넣기 · 지우기는 언제나 최신 줄에 듣는다.
     * **넣기가 지우기보다 먼저다** - MySQL 의 범위 지우기는 이웃 대상과 맞닿은 간격까지 잠가서, 지우고 넣으면 서로 기다리다 물린다.
     * 그 간격은 부른 쪽이 커밋할 때까지 잠긴다 - 여러 대상을 한 트랜잭션에서 바꾸는 앱은 READ COMMITTED 로 연다(docs/modules/tagging.md).
     */
    override fun replace(kind: String, targetId: String, tags: List<String>, at: Instant) {
        transaction.executeWithoutResult {
            val target = mapOf("kind" to kind, "target_id" to targetId)
            jdbc.update(dialect.insertIgnore("content_tag_targets", TARGET_COLUMNS, TARGET_COLUMNS), target)
            jdbc.queryForList("select target_id from content_tag_targets where kind = :kind and target_id = :target_id for update", target, String::class.java)
            tags.forEach { tag ->
                jdbc.update(
                    dialect.insertIgnore("content_tags", TAG_COLUMNS, listOf("kind", "target_id", "tag")),
                    MapSqlParameterSource(target).addValue("tag", tag).addValue("created_at", dialect.instantParam(at)),
                )
            }
            val others = if (tags.isEmpty()) "" else " and tag not in (:tags)"
            jdbc.update("delete from content_tags where kind = :kind and target_id = :target_id$others", target + ("tags" to tags))
        }
    }

    override fun find(kind: String, targetIds: Collection<String>): Map<String, Set<String>> {
        if (targetIds.isEmpty()) return emptyMap()
        return jdbc.query(
            "select target_id, tag from content_tags where kind = :kind and target_id in (:ids)",
            mapOf("kind" to kind, "ids" to targetIds),
        ) { rs, _ -> rs.getString("target_id") to rs.getString("tag") }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
    }

    override fun targets(kind: String, tag: String, after: String?, limit: Int): List<String> =
        jdbc.queryForList(
            "select target_id from content_tags where kind = :kind and tag = :tag and target_id > :after order by target_id limit :limit",
            mapOf("kind" to kind, "tag" to tag, "after" to (after ?: ""), "limit" to limit),   // id 는 비지 않으므로 '' 다음이 처음이다
            String::class.java,
        ).filterNotNull()

    override fun counts(kind: String): Map<String, Long> =
        jdbc.query("select tag, count(*) as targets from content_tags where kind = :kind group by tag", mapOf("kind" to kind)) { rs, _ ->
            rs.getString("tag") to rs.getLong("targets")
        }.toMap()

    private companion object {
        val TARGET_COLUMNS = listOf("kind", "target_id")
        val TAG_COLUMNS = listOf("kind", "target_id", "tag", "created_at")
    }
}
