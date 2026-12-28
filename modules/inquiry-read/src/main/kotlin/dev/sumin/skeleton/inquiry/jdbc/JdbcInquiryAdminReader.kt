package dev.sumin.skeleton.inquiry.jdbc

import dev.sumin.skeleton.inquiry.Inquiry
import dev.sumin.skeleton.inquiry.InquiryAdminReader
import dev.sumin.skeleton.inquiry.InquiryFilter
import dev.sumin.skeleton.inquiry.InquiryKind
import dev.sumin.skeleton.inquiry.InquiryPage
import dev.sumin.skeleton.inquiry.InquiryReply
import dev.sumin.skeleton.inquiry.InquiryStatus
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/** [toInquiry] 가 읽는 칸 — select * 를 쓰지 않는다 (PgBouncer 준비 문장, NoSelectStarRulesTest). 저장소(`inquiry-jdbc`)도 같은 것을 쓴다 */
const val INQUIRY_COLUMNS = "id, kind, body, reply_email, account_id, context, lang, status, created_at, handled_at, " +
    "reply_body, replied_at, replied_by"

/** `inquiries` 한 줄 → [Inquiry]. 저장소(`inquiry-jdbc`)도 같은 것을 쓴다 */
fun ResultSet.toInquiry(dialect: SqlDialect) = Inquiry(
    id = getLong("id"),
    kind = InquiryKind.valueOf(getString("kind")),
    body = getString("body"),
    replyEmail = getString("reply_email"),
    accountId = getString("account_id"),
    context = getString("context"),
    lang = getString("lang"),
    status = InquiryStatus.valueOf(getString("status")),
    createdAt = dialect.readInstant(this, "created_at")!!,
    handledAt = dialect.readInstant(this, "handled_at"),
    reply = getString("reply_body")?.let { InquiryReply(it, dialect.readInstant(this, "replied_at")!!, getString("replied_by")) },
)

/** [InquiryAdminReader] 의 JDBC 판 — select 만 한다. 읽기 전용 DB 계정으로도 돈다 */
class JdbcInquiryAdminReader(
    private val jdbc: NamedParameterJdbcTemplate,
    private val dialect: SqlDialect,
) : InquiryAdminReader {
    override fun page(filter: InquiryFilter, page: Int, size: Int): InquiryPage {
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, MAX_SIZE)
        val params = MapSqlParameterSource()
        val where = buildList {
            filter.status?.let { add("status = :status"); params.addValue("status", it.name) }
            filter.kind?.let { add("kind = :kind"); params.addValue("kind", it.name) }
            filter.replied?.let { add(if (it) "reply_body is not null" else "reply_body is null") }
        }.takeIf { it.isNotEmpty() }?.joinToString(" and ", prefix = "where ").orEmpty()
        val total = jdbc.queryForObject("select count(*) from inquiries $where", params, Long::class.java) ?: 0L
        params.addValue("limit", safeSize).addValue("offset", safePage.toLong() * safeSize)
        val items = jdbc.query(
            "select $INQUIRY_COLUMNS from inquiries $where order by created_at desc, id desc limit :limit offset :offset",
            params,
        ) { rs, _ -> rs.toInquiry(dialect) }
        return InquiryPage(items, total, safePage, safeSize)
    }

    override fun get(id: Long): Inquiry? =
        jdbc.query("select $INQUIRY_COLUMNS from inquiries where id = :id", mapOf("id" to id)) { rs, _ -> rs.toInquiry(dialect) }.firstOrNull()

    private companion object {
        const val MAX_SIZE = 200
    }
}
