package dev.sumin.skeleton.screening.jdbc

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.screening.RejectionCursor
import dev.sumin.skeleton.screening.RejectionRow
import dev.sumin.skeleton.screening.ScreeningStore
import dev.sumin.skeleton.screening.ScreeningTerm
import dev.sumin.skeleton.screening.StatRow
import java.time.Instant
import java.time.LocalDate
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionOperations

/**
 * 표 셋(`screening_terms` · `screening_stats` · `screening_rejections`). 횟수는 「없으면 0 으로 넣고(두 방언 공통 insert-ignore) 이어서 하나 올린다」 -
 * 하루의 첫 두 요청이 겹쳐도 오류도 잃는 횟수도 없다. 거절 목록은 `(created_at desc, id desc)` 인덱스를 타는 키셋.
 */
class JdbcScreeningStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val transactions: TransactionOperations,
    private val dialect: SqlDialect,
) : ScreeningStore {
    override fun <T> transaction(block: () -> T): T = transactions.execute { block() }!!

    override fun terms(kind: String?): List<ScreeningTerm> =
        jdbc.query(
            "select kind, normalized, term from screening_terms ${if (kind != null) "where kind = :kind" else ""} order by kind, normalized",
            MapSqlParameterSource().apply { if (kind != null) addValue("kind", kind) },
        ) { rs, _ -> ScreeningTerm(rs.getString("kind"), rs.getString("normalized"), rs.getString("term")) }

    /** 영향 줄 수는 방언마다 뜻이 달라(MySQL 의 `on duplicate key update` 는 같은 값이어도 1) 먼저 있는지 본다 - 겹쳐도 한 줄이고, 틀리는 건 운영 기록 한 줄뿐이다 */
    override fun addTerm(term: ScreeningTerm): Boolean {
        val key = mapOf("kind" to term.kind, "normalized" to term.normalized)
        if (jdbc.queryForObject("select count(*) from screening_terms where kind = :kind and normalized = :normalized", key, Int::class.java)!! > 0) return false
        jdbc.update(dialect.insertIgnore("screening_terms", listOf("kind", "normalized", "term"), listOf("kind", "normalized")), key + ("term" to term.term))
        return true
    }

    override fun removeTerm(kind: String, normalized: String): Boolean =
        jdbc.update("delete from screening_terms where kind = :kind and normalized = :normalized", mapOf("kind" to kind, "normalized" to normalized)) > 0

    override fun count(day: LocalDate, kind: String, term: String) {
        val key = mapOf("stat_day" to day, "kind" to kind, "term" to term)
        jdbc.update(dialect.insertIgnore("screening_stats", listOf("stat_day", "kind", "term", "hits"), listOf("stat_day", "kind", "term")), key + ("hits" to 0))
        jdbc.update("update screening_stats set hits = hits + 1 where stat_day = :stat_day and kind = :kind and term = :term", key)
    }

    override fun stats(from: LocalDate): List<StatRow> =
        jdbc.query("select stat_day, kind, term, hits from screening_stats where stat_day >= :from order by stat_day desc, kind, term", mapOf("from" to from)) { rs, _ ->
            StatRow(rs.getObject("stat_day", LocalDate::class.java), rs.getString("kind"), rs.getString("term"), rs.getInt("hits"))
        }

    override fun addRejection(ref: String?, terms: String, createdAt: Instant) {
        jdbc.update(
            "insert into screening_rejections (ref, terms, created_at) values (:ref, :terms, :created_at)",
            MapSqlParameterSource().addValue("ref", ref).addValue("terms", terms).addValue("created_at", dialect.instantParam(createdAt)),
        )
    }

    override fun rejections(before: RejectionCursor?, limit: Int): List<RejectionRow> {
        val params = MapSqlParameterSource().addValue("limit", limit)
        if (before != null) params.addValue("t", dialect.instantParam(before.createdAt)).addValue("id", before.id)
        val where = if (before != null) "where created_at < :t or (created_at = :t and id < :id)" else ""
        return jdbc.query("select id, ref, terms, created_at from screening_rejections $where order by created_at desc, id desc limit :limit", params) { rs, _ ->
            RejectionRow(rs.getLong("id"), rs.getString("ref"), rs.getString("terms"), dialect.readInstant(rs, "created_at")!!)
        }
    }
}
