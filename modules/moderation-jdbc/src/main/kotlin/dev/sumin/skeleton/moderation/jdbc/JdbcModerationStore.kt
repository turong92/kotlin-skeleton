package dev.sumin.skeleton.moderation.jdbc

import dev.sumin.skeleton.moderation.HiddenBy
import dev.sumin.skeleton.moderation.ModerationStatus
import dev.sumin.skeleton.moderation.ModerationStore
import dev.sumin.skeleton.moderation.ModerationTarget
import dev.sumin.skeleton.moderation.QueueCursor
import dev.sumin.skeleton.moderation.QueueDetail
import dev.sumin.skeleton.moderation.QueueRow
import dev.sumin.skeleton.moderation.ReportSnapshots
import dev.sumin.skeleton.moderation.Resolution
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.RowCallbackHandler
import java.time.Instant
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionOperations

/**
 * 표 둘(`moderation_targets` · `moderation_reports`). 대상 행이 잠금 하나다 - 신고 · 처리는 먼저 [lockTarget] 으로 그 행을 `FOR UPDATE` 로 잡고 시작하므로
 * 같은 대상의 동시 요청이 한 줄로 서고, 「이미 신고했나」 확인과 insert 사이에 다른 요청이 끼지 않는다(insert-ignore 의 갱신 행 수는 MySQL 에서 믿을 수 없다).
 */
class JdbcModerationStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val transactions: TransactionOperations,
    private val dialect: SqlDialect,
) : ModerationStore {
    override fun <T> transaction(block: () -> T): T = transactions.execute { block() }!!

    override fun lockTarget(kind: String, id: String, now: Instant): ModerationTarget {
        val params = MapSqlParameterSource()
            .addValue("target_kind", kind).addValue("target_id", id)
            .addValue("status", ModerationStatus.OPEN.name).addValue("hidden_by", null)
            .addValue("restorable", true).addValue("count_since", null)
            .addValue("updated_at", dialect.instantParam(now)).addValue("updated_by", null)
        jdbc.update(
            dialect.insertIgnore(
                "moderation_targets",
                listOf("target_kind", "target_id", "status", "hidden_by", "restorable", "count_since", "updated_at", "updated_by"),
                listOf("target_kind", "target_id"),
            ),
            params,
        )
        return jdbc.query("$SELECT_TARGET where target_kind = :kind and target_id = :id for update", mapOf("kind" to kind, "id" to id), ::target).single()
    }

    override fun saveTarget(target: ModerationTarget) {
        jdbc.update(
            "update moderation_targets set status = :status, hidden_by = :hidden_by, restorable = :restorable, count_since = :count_since, " +
                "updated_at = :updated_at, updated_by = :updated_by where target_kind = :kind and target_id = :id",
            MapSqlParameterSource()
                .addValue("status", target.status.name).addValue("hidden_by", target.hiddenBy?.name)
                .addValue("restorable", target.restorable).addValue("count_since", dialect.instantParam(target.countSince))
                .addValue("updated_at", dialect.instantParam(target.updatedAt)).addValue("updated_by", target.updatedBy)
                .addValue("kind", target.kind).addValue("id", target.id),
        )
    }

    override fun find(kind: String, id: String): ModerationTarget? =
        jdbc.query("$SELECT_TARGET where target_kind = :kind and target_id = :id", mapOf("kind" to kind, "id" to id), ::target).firstOrNull()

    // `for share` = 잠금 읽기(현재 읽기) - MySQL REPEATABLE READ 에서 바깥 트랜잭션의 옛 스냅숏이 아니라 커밋된 최신을 본다(PG · MySQL 8 모두 같은 문법).
    // 집계 함수에는 못 붙이므로 줄을 잠그는 안쪽 select 를 센다.
    override fun reportExists(kind: String, id: String, reporterId: String): Boolean =
        jdbc.queryForObject(
            "select count(*) from (select id from moderation_reports where target_kind = :kind and target_id = :id and reporter_id = :reporter for share) r",
            mapOf("kind" to kind, "id" to id, "reporter" to reporterId),
            Long::class.java,
        )!! > 0

    override fun openReportExists(kind: String, id: String, countedOnly: Boolean): Boolean =
        jdbc.queryForObject(
            "select count(*) from (select id from moderation_reports where target_kind = :kind and target_id = :id and resolution is null" +
                (if (countedOnly) " and counted" else "") + " for share) r",
            mapOf("kind" to kind, "id" to id),
            Long::class.java,
        )!! > 0

    override fun forget(kind: String, id: String) {
        val key = mapOf("kind" to kind, "id" to id)
        jdbc.update("delete from moderation_reports where target_kind = :kind and target_id = :id", key)
        jdbc.update("delete from moderation_targets where target_kind = :kind and target_id = :id", key)
    }

    override fun insertReport(kind: String, id: String, reporterId: String, reason: String, counted: Boolean, snapshot: String?, now: Instant): Boolean =
        try {
            jdbc.update(
                "insert into moderation_reports (target_kind, target_id, reporter_id, reason, counted, snapshot, created_at) " +
                    "values (:kind, :id, :reporter, :reason, :counted, :snapshot, :now)",
                MapSqlParameterSource()
                    .addValue("kind", kind).addValue("id", id).addValue("reporter", reporterId).addValue("reason", reason)
                    .addValue("counted", counted).addValue("snapshot", snapshot).addValue("now", dialect.instantParam(now)),
            )
            true
        } catch (_: DuplicateKeyException) {
            // 대상 행 잠금 아래에서는 거의 닿지 않는 방어선 - MySQL 은 트랜잭션이 살아 있다(PG 는 이미 잠금 읽기가 먼저 막는다)
            false
        }

    override fun countCounted(kind: String, id: String, since: Instant?): Long {
        val params = MapSqlParameterSource().addValue("kind", kind).addValue("id", id)
        var sql = "select id from moderation_reports where target_kind = :kind and target_id = :id and counted = true " +
            "and (resolution is null or resolution <> 'DISMISSED')"
        if (since != null) {
            sql += " and created_at > :since"
            params.addValue("since", dialect.instantParam(since))
        }
        return jdbc.queryForObject("select count(*) from ($sql for share) c", params, Long::class.java)!!
    }

    /**
     * `reporter_id` 로 찾는 인덱스가 없어 표를 훑는다 - 탈퇴를 확정하는 배치에서만 부른다. 훑기는 잠그지 않는 읽기로 하고 고치기는 기본 키로 한다:
     * 한 문장으로 고치면 MySQL(REPEATABLE READ)이 훑은 줄을 모두 잠가 그동안 신고와 처리가 기다린다.
     */
    override fun anonymizeReporter(accountId: String, tombstone: String) {
        val mine = jdbc.query(
            "select r.id, r.snapshot, exists (select 1 from moderation_reports t where t.target_kind = r.target_kind and t.target_id = r.target_id " +
                "and t.reporter_id = :tombstone) as taken from moderation_reports r where r.reporter_id = :account",
            mapOf("tombstone" to tombstone, "account" to accountId),
        ) { rs, _ -> Triple(rs.getLong("id"), rs.getString("snapshot"), rs.getBoolean("taken")) }
        mine.forEach { (id, snapshot, taken) ->
            if (taken) {
                jdbc.update("delete from moderation_reports where id = :id", mapOf("id" to id))
            } else {
                // 그 사이 처리돼 비워진 사본은 되살리지 않는다
                jdbc.update(
                    "update moderation_reports set reporter_id = :tombstone, snapshot = case when snapshot is null then null else :snapshot end where id = :id",
                    MapSqlParameterSource().addValue("tombstone", tombstone).addValue("snapshot", snapshot?.let(ReportSnapshots::withoutNote)).addValue("id", id),
                )
            }
        }
    }

    override fun resolveOpen(kind: String, id: String, resolution: Resolution, by: String, now: Instant): Int =
        jdbc.update(
            "update moderation_reports set resolution = :resolution, resolved_by = :by, resolved_at = :now, snapshot = null " +
                "where target_kind = :kind and target_id = :id and resolution is null",
            MapSqlParameterSource().addValue("resolution", resolution.name).addValue("by", by).addValue("now", dialect.instantParam(now))
                .addValue("kind", kind).addValue("id", id),
        )

    override fun queue(kind: String?, after: QueueCursor?, limit: Int): List<QueueRow> {
        val params = MapSqlParameterSource().addValue("limit", limit)
        if (kind != null) params.addValue("kind", kind)
        if (after != null) {
            params.addValue("cursor_latest", dialect.instantParam(after.latest)).addValue("cursor_kind", after.kind).addValue("cursor_id", after.id)
        }
        return jdbc.query(queueSql(withCursor = after != null, withKind = kind != null), params) { rs, _ ->
            QueueRow(rs.getString("target_kind"), rs.getString("target_id"), rs.getLong("open_reports"), dialect.readInstant(rs, "latest_at")!!)
        }
    }

    override fun queueDetails(rows: List<QueueRow>): Map<Pair<String, String>, Pair<QueueDetail, ModerationTarget?>> {
        if (rows.isEmpty()) return emptyMap()
        val params = MapSqlParameterSource()
        val keys = rows.indices.joinToString(", ") { i ->
            params.addValue("k$i", rows[i].kind).addValue("i$i", rows[i].id)
            "(:k$i, :i$i)"
        }
        val reasons = HashMap<Pair<String, String>, MutableMap<String, Long>>()
        jdbc.query(
            "select target_kind, target_id, reason, count(*) as n from moderation_reports where resolution is null and (target_kind, target_id) in ($keys) " +
                "group by target_kind, target_id, reason",
            params,
            RowCallbackHandler { rs ->
            reasons.getOrPut(rs.getString("target_kind") to rs.getString("target_id")) { LinkedHashMap() }[rs.getString("reason")] = rs.getLong("n")
            },
        )
        val snapshots = HashMap<Pair<String, String>, String?>()
        jdbc.query(
            "select target_kind, target_id, snapshot from moderation_reports where id in (select max(id) from moderation_reports " +
                "where resolution is null and snapshot is not null and (target_kind, target_id) in ($keys) group by target_kind, target_id)",
            params,
            RowCallbackHandler { rs ->
            snapshots[rs.getString("target_kind") to rs.getString("target_id")] = rs.getString("snapshot")
            },
        )
        val targets = jdbc.query("$SELECT_TARGET where (target_kind, target_id) in ($keys)", params, ::target).associateBy { it.kind to it.id }
        return rows.associate { row ->
            val key = row.kind to row.id
            key to (QueueDetail(reasons[key].orEmpty(), snapshots[key]) to targets[key])
        }
    }

    override fun hiddenIds(kind: String, ids: Collection<String>): Set<String> =
        jdbc.queryForList(
            "select target_id from moderation_targets where target_kind = :kind and status = 'HIDDEN' and target_id in (:ids)",
            mapOf("kind" to kind, "ids" to ids),
            String::class.java,
        ).filterNotNull().toSet()

    override fun targets(status: ModerationStatus?, kind: String?, afterKind: String?, afterId: String?, limit: Int): List<ModerationTarget> {
        val params = MapSqlParameterSource().addValue("limit", limit)
        val where = mutableListOf<String>()
        if (status != null) { where += "status = :status"; params.addValue("status", status.name) }
        if (kind != null) { where += "target_kind = :kind"; params.addValue("kind", kind) }
        if (afterKind != null && afterId != null) {
            where += "(target_kind, target_id) > (:after_kind, :after_id)"
            params.addValue("after_kind", afterKind).addValue("after_id", afterId)
        }
        val clause = if (where.isEmpty()) "" else " where " + where.joinToString(" and ")
        return jdbc.query("$SELECT_TARGET$clause order by target_kind, target_id limit :limit", params, ::target)
    }

    private fun target(rs: ResultSet, @Suppress("UNUSED_PARAMETER") row: Int) = ModerationTarget(
        kind = rs.getString("target_kind"),
        id = rs.getString("target_id"),
        status = ModerationStatus.valueOf(rs.getString("status")),
        hiddenBy = rs.getString("hidden_by")?.let(HiddenBy::valueOf),
        restorable = rs.getBoolean("restorable"),
        countSince = dialect.readInstant(rs, "count_since"),
        updatedAt = dialect.readInstant(rs, "updated_at")!!,
        updatedBy = rs.getString("updated_by"),
    )

    companion object {
        private const val SELECT_TARGET = "select target_kind, target_id, status, hidden_by, restorable, count_since, updated_at, updated_by from moderation_targets"

        /**
         * 열린 신고가 있는 대상을 최근 신고 순으로. 열린 신고만 읽으므로(`resolution is null`) 처리된 신고가 쌓여도 부분 인덱스(PostgreSQL)·
         * `(resolution, …)` 인덱스(MySQL)만 탄다. 정렬을 전부 내림차순으로 맞춰 행 비교 커서가 된다. 시험이 이 문장으로 EXPLAIN 한다.
         */
        fun queueSql(withCursor: Boolean, withKind: Boolean = true): String =
            "select target_kind, target_id, count(*) as open_reports, max(created_at) as latest_at from moderation_reports where resolution is null" +
                (if (withKind) " and target_kind = :kind" else "") +
                " group by target_kind, target_id" +
                (if (withCursor) " having (max(created_at), target_kind, target_id) < (:cursor_latest, :cursor_kind, :cursor_id)" else "") +
                " order by latest_at desc, target_kind desc, target_id desc limit :limit"
    }
}
