package dev.sumin.skeleton.coupon.jdbc

import dev.sumin.skeleton.common.discount.DiscountPurpose
import dev.sumin.skeleton.common.discount.DiscountStage
import dev.sumin.skeleton.common.discount.DiscountStageType
import dev.sumin.skeleton.common.erasure.AccountTombstone
import dev.sumin.skeleton.coupon.Coupon
import dev.sumin.skeleton.coupon.CouponCodeRecord
import dev.sumin.skeleton.coupon.CouponDefinition
import dev.sumin.skeleton.coupon.CouponDefinitionStatus
import dev.sumin.skeleton.coupon.CouponScope
import dev.sumin.skeleton.coupon.CouponSource
import dev.sumin.skeleton.coupon.CouponStatus
import dev.sumin.skeleton.coupon.CouponStore
import dev.sumin.skeleton.json.JsonCodec
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.util.EnumMap
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** 단계 한 줄의 저장 모양 - 도메인 타입의 검사(`init`)를 거치지 않고 읽고 쓰는 날값 */
data class StageDoc(val type: String = "FREE", val value: Long = 0, val maxDiscount: Long? = null, val periods: Int? = null)

data class ScopeDoc(
    val purposes: List<String> = emptyList(),
    val itemTypes: List<String> = emptyList(),
    val itemRefs: List<String> = emptyList(),
    val planCodes: List<String> = emptyList(),
)

/**
 * 쿠폰 표 넷(`coupon_definitions` · `coupons` · `coupon_codes` · `coupon_code_redemptions`). 상태 전이는 모두 `where status = …` 조건부 갱신이라 동시에 와도 한쪽만 이긴다.
 * 넣기는 [SqlDialect.insertIgnore](PG 에서 유니크 위반 예외는 호출자 트랜잭션 전체를 abort 시킨다)이고 **넣었는지는 내가 만든 id 가 있는지로 본다**
 * (MySQL 의 `on duplicate key update` 는 이미 있는 행에도 1 을 돌려준다). 잠금 읽기(`for update`)는 두 DB 모두 현재 값을 읽는다.
 */
class JdbcCouponStore(
    private val jdbc: NamedParameterJdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val dialect: SqlDialect,
    private val json: JsonCodec,
    /** 현황 숫자([countByStatus])에서 시험 계정을 뺀다 - 같은 화면의 할인 합계(`DiscountTotals`)와 맞추려고 */
    private val filter: dev.sumin.skeleton.common.account.TestAccountFilter = dev.sumin.skeleton.common.account.TestAccountFilter.NONE,
) : CouponStore {
    private val transactions = TransactionTemplate(transactionManager)

    override fun <T> inTransaction(block: () -> T): T = transactions.execute { block() }

    // 정의

    override fun insertDefinition(definition: CouponDefinition) {
        jdbc.update(
            """
            insert into coupon_definitions (id, name, status, stages_json, currency, min_amount, scope_json, first_purchase_only, valid_days, valid_until,
                issue_limit, issued_count, per_account_limit, created_at, updated_at, issue_starts_at, issue_ends_at, valid_from)
            values (:id, :name, :status, :stages, :currency, :min_amount, :scope, :first_purchase_only, :valid_days, :valid_until,
                :issue_limit, :issued_count, :per_account_limit, :created_at, :updated_at, :issue_starts_at, :issue_ends_at, :valid_from)
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("id", definition.id)
                .addValue("name", definition.name)
                .addValue("status", definition.status.name)
                .addValue("stages", json.canonicalString(json.toDocument(definition.stages.map { StageDoc(it.type.name, it.value, it.maxDiscount, it.periods) })))
                .addValue("currency", definition.currency, Types.VARCHAR)
                .addValue("min_amount", definition.minAmount, Types.BIGINT)
                .addValue("scope", json.canonicalString(json.toDocument(ScopeDoc(definition.scope.purposes.map { it.name }, definition.scope.itemTypes, definition.scope.itemRefs, definition.scope.planCodes))))
                .addValue("first_purchase_only", definition.firstPurchaseOnly)
                .addValue("valid_days", definition.validDays, Types.INTEGER)
                .addValue("valid_until", instant(definition.validUntil))
                .addValue("issue_limit", definition.issueLimit, Types.INTEGER)
                .addValue("issued_count", definition.issuedCount)
                .addValue("per_account_limit", definition.perAccountLimit)
                .addValue("created_at", instant(definition.createdAt))
                .addValue("updated_at", instant(definition.updatedAt))
                .addValue("issue_starts_at", instant(definition.issueStartsAt))
                .addValue("issue_ends_at", instant(definition.issueEndsAt))
                .addValue("valid_from", instant(definition.validFrom)),
        )
    }

    override fun findDefinition(id: String): CouponDefinition? =
        jdbc.query("select $DEFINITION_SELECT from coupon_definitions where id = :id", mapOf("id" to id)) { rs, _ -> rs.toDefinition() }.firstOrNull()

    override fun lockDefinition(id: String): CouponDefinition? =
        jdbc.query("select $DEFINITION_SELECT from coupon_definitions where id = :id for update", mapOf("id" to id)) { rs, _ -> rs.toDefinition() }.firstOrNull()

    override fun findDefinitions(ids: Collection<String>): Map<String, CouponDefinition> {
        if (ids.isEmpty()) return emptyMap()
        return jdbc.query("select $DEFINITION_SELECT from coupon_definitions where id in (:ids)", mapOf("ids" to ids.toList())) { rs, _ -> rs.toDefinition() }.associateBy { it.id }
    }

    override fun listDefinitions(limit: Int): List<CouponDefinition> =
        jdbc.query("select $DEFINITION_SELECT from coupon_definitions order by id desc limit :limit", mapOf("limit" to limit)) { rs, _ -> rs.toDefinition() }

    override fun updateDefinitionStatus(id: String, status: CouponDefinitionStatus, at: Instant): Boolean =
        jdbc.update("update coupon_definitions set status = :status, updated_at = :at where id = :id", mapOf("id" to id, "status" to status.name, "at" to instant(at))) == 1

    override fun incrementIssued(id: String, at: Instant) {
        jdbc.update("update coupon_definitions set issued_count = issued_count + 1, updated_at = :at where id = :id", mapOf("id" to id, "at" to instant(at)))
    }

    // 현황

    override fun countByStatus(definitionId: String, now: Instant): Map<CouponStatus, Int> {
        val counts = EnumMap<CouponStatus, Int>(CouponStatus::class.java)
        // 한 문장으로 읽는다 - 상태별 수와 「기한이 지났지만 아직 AVAILABLE 로 적힌」 수가 같은 시점이다
        jdbc.query(
            "select status, count(*) as n, sum(case when status = 'AVAILABLE' and expires_at is not null and expires_at <= :now then 1 else 0 end) as lapsed " +
                "from coupons where definition_id = :d and ${filter.notTestSql("coupons.account_id")} group by status",
            mapOf("d" to definitionId, "now" to instant(now)),
        ) { rs ->
            val status = CouponStatus.valueOf(rs.getString("status"))
            val lapsed = rs.getInt("lapsed")   // AVAILABLE 줄만 0 이 아닐 수 있다
            counts[status] = (counts[status] ?: 0) + rs.getInt("n") - lapsed
            if (lapsed > 0) counts[CouponStatus.EXPIRED] = (counts[CouponStatus.EXPIRED] ?: 0) + lapsed
        }
        return counts
    }

    override fun usedCouponIds(definitionId: String, after: String?, limit: Int): List<String> =
        jdbc.queryForList(
            "select id from coupons where definition_id = :d and status = 'USED' and (:after is null or id > :after) order by id limit :limit",
            MapSqlParameterSource().addValue("d", definitionId).addValue("after", after, Types.VARCHAR).addValue("limit", limit),
            String::class.java,
        ).filterNotNull()

    override fun pageByDefinition(definitionId: String, status: CouponStatus?, before: String?, limit: Int, now: Instant): List<Coupon> {
        val effective = when (status) {
            null -> ""
            CouponStatus.AVAILABLE -> " and status = 'AVAILABLE' and (expires_at is null or expires_at > :now)"
            CouponStatus.EXPIRED -> " and (status = 'EXPIRED' or (status = 'AVAILABLE' and expires_at is not null and expires_at <= :now))"
            else -> " and status = '${status.name}'"
        }
        return jdbc.query(
            "select $COUPON_SELECT from coupons where definition_id = :d$effective and (:before is null or id < :before) order by id desc limit :limit",
            MapSqlParameterSource().addValue("d", definitionId).addValue("now", instant(now)).addValue("before", before, Types.VARCHAR).addValue("limit", limit),
        ) { rs, _ -> rs.toCoupon() }
    }

    // 쿠폰

    override fun insertCouponIfAbsent(coupon: Coupon): Boolean {
        jdbc.update(
            dialect.insertIgnore("coupons", COUPON_COLUMNS, listOf("source_type", "source_ref")),
            MapSqlParameterSource()
                .addValue("id", coupon.id)
                .addValue("definition_id", coupon.definitionId)
                .addValue("account_id", coupon.accountId)
                .addValue("status", coupon.status.name)
                .addValue("holder_ref", coupon.holderRef, Types.VARCHAR)
                .addValue("source_type", coupon.sourceType.name)
                .addValue("source_ref", coupon.sourceRef)
                .addValue("expires_at", instant(coupon.expiresAt))
                .addValue("used_at", instant(coupon.usedAt))
                .addValue("created_at", instant(coupon.createdAt))
                .addValue("updated_at", instant(coupon.updatedAt)),
        )
        return jdbc.queryForObject("select count(*) from coupons where id = :id", mapOf("id" to coupon.id), Long::class.java) == 1L
    }

    override fun findCoupon(id: String): Coupon? =
        jdbc.query("select $COUPON_SELECT from coupons where id = :id", mapOf("id" to id)) { rs, _ -> rs.toCoupon() }.firstOrNull()

    override fun lockBySource(sourceType: CouponSource, sourceRef: String): Coupon? =
        jdbc.query(
            "select $COUPON_SELECT from coupons where source_type = :type and source_ref = :ref for update",
            mapOf("type" to sourceType.name, "ref" to sourceRef),
        ) { rs, _ -> rs.toCoupon() }.firstOrNull()

    override fun lockByAccountAndDefinition(accountId: String, definitionId: String): List<Coupon> =
        jdbc.query(
            "select $COUPON_SELECT from coupons where account_id = :a and definition_id = :d for update",
            mapOf("a" to accountId, "d" to definitionId),
        ) { rs, _ -> rs.toCoupon() }

    override fun listByAccount(accountId: String, limit: Int): List<Coupon> =
        jdbc.query("select $COUPON_SELECT from coupons where account_id = :a order by id desc limit :limit", mapOf("a" to accountId, "limit" to limit)) { rs, _ -> rs.toCoupon() }

    override fun findByHolder(holderRef: String): Coupon? =
        jdbc.query("select $COUPON_SELECT from coupons where holder_ref = :h", mapOf("h" to holderRef)) { rs, _ -> rs.toCoupon() }.firstOrNull()

    override fun reserve(id: String, accountId: String, holderRef: String, now: Instant): Boolean =
        jdbc.update(
            "update coupons set status = 'RESERVED', holder_ref = :h, updated_at = :now " +
                "where id = :id and account_id = :a and status = 'AVAILABLE' and (expires_at is null or expires_at > :now)",
            mapOf("id" to id, "a" to accountId, "h" to holderRef, "now" to instant(now)),
        ) == 1

    override fun confirm(holderRef: String, now: Instant): Boolean =
        jdbc.update(
            "update coupons set status = 'USED', used_at = :now, updated_at = :now where holder_ref = :h and status in ('RESERVED', 'AVAILABLE', 'EXPIRED')",
            mapOf("h" to holderRef, "now" to instant(now)),
        ) == 1

    override fun release(holderRef: String, now: Instant): Boolean = back(holderRef, "RESERVED", now)

    override fun restore(holderRef: String, now: Instant): Boolean = back(holderRef, "USED", now)

    override fun revoke(id: String, now: Instant): Boolean =
        jdbc.update("update coupons set status = 'REVOKED', updated_at = :now where id = :id and status = 'AVAILABLE'", mapOf("id" to id, "now" to instant(now))) == 1

    /** [from] 상태로 이 주문이 쥔 쿠폰을 `AVAILABLE` 로 - 기한이 지났으면 `EXPIRED` */
    private fun back(holderRef: String, from: String, now: Instant): Boolean =
        jdbc.update(
            // used_at 을 status 보다 먼저 쓴다 - MySQL 은 set 절을 왼쪽부터 평가해 status 를 먼저 바꾸면 used_at 이 옛 상태를 못 본다
            "update coupons set used_at = case when status = 'USED' then null else used_at end, " +
                "status = case when expires_at is not null and expires_at <= :now then 'EXPIRED' when account_id like :erased then 'REVOKED' else 'AVAILABLE' end, " +
                "updated_at = :now where holder_ref = :h and status = :from",
            // 비식별 계정(탈퇴) 소유의 쿠폰은 풀려도 쓸 사람이 없다 - 기한 안이면 `REVOKED`
            mapOf("h" to holderRef, "from" to from, "now" to instant(now), "erased" to AccountTombstone.PREFIX + "%"),
        ) == 1

    // 공용 코드

    override fun insertCode(code: CouponCodeRecord) {
        jdbc.update(
            "insert into coupon_codes (code, definition_id, max_redemptions, redeemed_count, expires_at, created_at) values (:code, :d, :max, :count, :expires, :created)",
            MapSqlParameterSource()
                .addValue("code", code.code)
                .addValue("d", code.definitionId)
                .addValue("max", code.maxRedemptions, Types.INTEGER)
                .addValue("count", code.redeemedCount)
                .addValue("expires", instant(code.expiresAt))
                .addValue("created", instant(code.createdAt)),
        )
    }

    override fun findCode(code: String): CouponCodeRecord? =
        jdbc.query("select $CODE_SELECT from coupon_codes where code = :c", mapOf("c" to code)) { rs, _ -> rs.toCode() }.firstOrNull()

    override fun lockCode(code: String): CouponCodeRecord? =
        jdbc.query("select $CODE_SELECT from coupon_codes where code = :c for update", mapOf("c" to code)) { rs, _ -> rs.toCode() }.firstOrNull()

    override fun hasRedeemed(code: String, accountId: String): Boolean =
        jdbc.queryForList("select code from coupon_code_redemptions where code = :c and account_id = :a for update", mapOf("c" to code, "a" to accountId), String::class.java).isNotEmpty()

    override fun insertRedemption(code: String, accountId: String) {
        jdbc.update("insert into coupon_code_redemptions (code, account_id) values (:c, :a)", mapOf("c" to code, "a" to accountId))
    }

    override fun incrementRedeemed(code: String) {
        jdbc.update("update coupon_codes set redeemed_count = redeemed_count + 1 where code = :c", mapOf("c" to code))
    }

    // 탈퇴

    override fun anonymizeAccount(accountId: String, tombstone: String, now: Instant): Int {
        // 쓰지 않은 쿠폰을 먼저 쓸 수 없게 하고(주인이 바뀌기 전에 - 아래 갱신이 계정 id 를 바꾼다), 그 뒤 계정 id 를 지운다. 공용 코드로 받은 줄의 출처 키(`<코드>:<계정 id>`)에도 계정 id 가 있어 함께 지운다
        jdbc.update(
            "update coupons set status = 'REVOKED', updated_at = :now where account_id = :a and status = 'AVAILABLE' and (expires_at is null or expires_at > :now)",
            mapOf("a" to accountId, "now" to instant(now)),
        )
        val changed = jdbc.update(
            "update coupons set source_ref = case when source_type = 'CODE' then concat('erased:', id) else source_ref end, account_id = :t where account_id = :a",
            mapOf("a" to accountId, "t" to tombstone),
        )
        jdbc.update("delete from coupon_code_redemptions where account_id = :a", mapOf("a" to accountId))
        return changed
    }

    // 읽기

    private fun instant(value: Instant?): Any? = dialect.instantParam(value)

    private fun ResultSet.toDefinition(): CouponDefinition {
        val stages = json.fromDocument(json.parse(getString("stages_json")), Array<StageDoc>::class).map {
            DiscountStage(DiscountStageType.valueOf(it.type), it.value, it.maxDiscount, it.periods)
        }
        val scope = json.fromDocument(json.parse(getString("scope_json")), ScopeDoc::class)
        return CouponDefinition(
            id = getString("id"),
            name = getString("name"),
            status = CouponDefinitionStatus.valueOf(getString("status")),
            stages = stages,
            currency = getString("currency"),
            minAmount = getLong("min_amount").takeUnless { wasNull() },
            scope = CouponScope(scope.purposes.map { DiscountPurpose.valueOf(it) }, scope.itemTypes, scope.itemRefs, scope.planCodes),
            firstPurchaseOnly = getBoolean("first_purchase_only"),
            validDays = getInt("valid_days").takeUnless { wasNull() },
            validUntil = dialect.readInstant(this, "valid_until"),
            issueLimit = getInt("issue_limit").takeUnless { wasNull() },
            issuedCount = getInt("issued_count"),
            perAccountLimit = getInt("per_account_limit"),
            createdAt = dialect.readInstant(this, "created_at")!!,
            updatedAt = dialect.readInstant(this, "updated_at")!!,
            issueStartsAt = dialect.readInstant(this, "issue_starts_at"),
            issueEndsAt = dialect.readInstant(this, "issue_ends_at"),
            validFrom = dialect.readInstant(this, "valid_from"),
        )
    }

    private fun ResultSet.toCoupon() = Coupon(
        id = getString("id"),
        definitionId = getString("definition_id"),
        accountId = getString("account_id"),
        status = CouponStatus.valueOf(getString("status")),
        holderRef = getString("holder_ref"),
        sourceType = CouponSource.valueOf(getString("source_type")),
        sourceRef = getString("source_ref"),
        expiresAt = dialect.readInstant(this, "expires_at"),
        usedAt = dialect.readInstant(this, "used_at"),
        createdAt = dialect.readInstant(this, "created_at")!!,
        updatedAt = dialect.readInstant(this, "updated_at")!!,
    )

    private fun ResultSet.toCode() = CouponCodeRecord(
        code = getString("code"),
        definitionId = getString("definition_id"),
        maxRedemptions = getInt("max_redemptions").takeUnless { wasNull() },
        redeemedCount = getInt("redeemed_count"),
        expiresAt = dialect.readInstant(this, "expires_at"),
        createdAt = dialect.readInstant(this, "created_at")!!,
    )

    private companion object {
        val COUPON_COLUMNS = listOf("id", "definition_id", "account_id", "status", "holder_ref", "source_type", "source_ref", "expires_at", "used_at", "created_at", "updated_at")

        // 행 매퍼가 읽는 칸 — 칸을 적어야 칸이 더해져도 준비 문장이 안 깨진다 (PgBouncer, NoSelectStarRulesTest)
        val COUPON_SELECT = COUPON_COLUMNS.joinToString()
        const val DEFINITION_SELECT = "id, name, status, stages_json, currency, min_amount, scope_json, first_purchase_only, valid_days, " +
            "valid_until, issue_limit, issued_count, per_account_limit, created_at, updated_at, issue_starts_at, issue_ends_at, valid_from"
        const val CODE_SELECT = "code, definition_id, max_redemptions, redeemed_count, expires_at, created_at"
    }
}
