package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.account.Account
import dev.sumin.skeleton.account.AccountName
import dev.sumin.skeleton.account.SetNameResult
import dev.sumin.skeleton.account.AddIdentityResult
import dev.sumin.skeleton.account.AccountPage
import dev.sumin.skeleton.account.AccountPatch
import dev.sumin.skeleton.account.AccountRepository
import dev.sumin.skeleton.account.AccountStatus
import dev.sumin.skeleton.account.ChangeEmailResult
import dev.sumin.skeleton.account.ClaimLoginIdResult
import dev.sumin.skeleton.account.challenge.ChallengePurposes
import dev.sumin.skeleton.account.GuardedResult
import dev.sumin.skeleton.account.MailboxProof
import dev.sumin.skeleton.account.SignInMethods
import dev.sumin.skeleton.account.Identity
import dev.sumin.skeleton.account.RemoveIdentityResult
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import java.time.Instant
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

/** account() 가 읽는 칸 — 칸을 적어야 PgBouncer 뒤 칸 추가 마이그레이션에 준비 문장이 깨지지 않는다 (NoSelectStarRulesTest) */
private const val ACCOUNT_COLUMNS =
    "id, email, email_verified, status, display_name, display_name_key, display_tag, locale, time_zone, created_at, updated_at, last_login_at, " +
        "suspended_reason, deleted_at, purge_after, erased_at, contact_email, login_id, avatar_key"

/** 별칭 `a` 를 붙인 [ACCOUNT_COLUMNS] — 다른 표와 묶는 질의용 */
private val ACCOUNT_COLUMNS_A = ACCOUNT_COLUMNS.split(", ").joinToString(", ") { "a.$it" }

/** identity() 가 읽는 칸 */
private const val IDENTITY_COLUMNS = "id, account_id, method, subject, verified, secret, metadata, created_at, last_used_at"

/**
 * [AccountRepository] 를 PostgreSQL · MySQL 로 구현한다. 규칙:
 *  - 유일성(이메일 · (method, subject))은 **일반 insert 의 유니크 위반**으로 판정한다 — 먼저 조회해 보고 넣는 방식도, `insertIgnore` 의 갱신 행 수도 믿지 않는다
 *    (MySQL 의 insert-ignore 구현은 이미 있는 행에도 1 을 돌려준다). 위반은 트랜잭션을 롤백시키고 호출자에게는 false 로 보인다.
 *  - 둘 이상의 행을 건드리는 연산은 한 트랜잭션이고, 계정 행을 `for update` 로 잠가 같은 계정에 대한 동시 연산(로그인 수단 동시 해제 …)을 줄 세운다.
 *  - 시각은 항상 [SqlDialect.instantParam] / [SqlDialect.readInstant].
 */
class JdbcAccountRepository(
    private val jdbc: NamedParameterJdbcTemplate,
    private val tx: TransactionTemplate,
    private val dialect: SqlDialect,
) : AccountRepository {
    override fun insert(account: Account, identities: List<Identity>, loginIdHash: String?): Boolean =
        LockRetry.run { insertOnce(account, identities, loginIdHash) }

    private fun insertOnce(account: Account, identities: List<Identity>, loginIdHash: String?): Boolean =
        try {
            tx.executeWithoutResult {
                // 해시(쓰인 아이디의 기본키)를 **먼저** 넣는다 — 정하기(`claimLoginIdOnce`)도 해시 → 아이디 열 순서라, 같은 아이디를 두고 맞서도 서로를 기다리는 고리가 생기지 않는다
                loginIdHash?.let { insertUsedLoginId(it, account.createdAt) }
                jdbc.update(
                    """
                    insert into accounts (id, email, email_verified, status, display_name, display_name_key, display_tag, locale, time_zone, created_at, updated_at, last_login_at, suspended_reason, deleted_at, purge_after, erased_at, login_id)
                    values (:id, :email, :verified, :status, :name, :nameKey, :tag, :locale, :tz, :created, :updated, :lastLogin, :suspended, :deleted, :purge, :erased, :loginId)
                    """.trimIndent(),
                    MapSqlParameterSource().addValue("id", account.id).addValue("email", account.email).addValue("verified", account.emailVerified)
                        .addValue("status", account.status.name).addValue("name", account.displayName).addValue("nameKey", account.displayNameKey).addValue("tag", account.displayTag).addValue("locale", account.locale).addValue("tz", account.timeZone)
                        .addValue("created", dialect.instantParam(account.createdAt)).addValue("updated", dialect.instantParam(account.updatedAt))
                        .addValue("lastLogin", dialect.instantParam(account.lastLoginAt)).addValue("suspended", account.suspendedReason)
                        .addValue("deleted", dialect.instantParam(account.deletedAt)).addValue("purge", dialect.instantParam(account.purgeAfter)).addValue("erased", dialect.instantParam(account.erasedAt))
                        .addValue("loginId", account.loginId),
                )
                account.roles.forEach { jdbc.update("insert into account_roles (account_id, role) values (:a, :r)", mapOf("a" to account.id, "r" to it)) }
                identities.forEach(::insertIdentity)
            }
            true
        } catch (_: DuplicateKeyException) {
            false
        }

    override fun findById(id: String): Account? = one("select $ACCOUNT_COLUMNS from accounts where id = :v", id)

    override fun findByIds(ids: Collection<String>): List<Account> =
        ids.toSet().chunked(NAMES_PER_STATEMENT).flatMap { chunk ->
            withRoles(jdbc.query("select $ACCOUNT_COLUMNS from accounts where id in (:ids)", mapOf("ids" to chunk)) { rs, _ -> rs.account(emptySet()) })
        }

    override fun findByEmail(email: String): Account? = one("select $ACCOUNT_COLUMNS from accounts where email = :v", email)

    override fun findByLoginId(loginId: String): Account? = one("select $ACCOUNT_COLUMNS from accounts where login_id = :v", loginId)

    override fun loginIdUsed(hash: String): Boolean =
        (jdbc.queryForObject("select count(*) from account_used_login_ids where hash = :h", mapOf("h" to hash), Int::class.java) ?: 0) > 0

    /** `used_at` 은 읽는 코드가 없다 — 날짜(UTC 자정)까지만 남겨, 계정 행의 `created_at` 과 이어 맞춰 해시를 계정에 잇지 못하게 한다 */
    private fun insertUsedLoginId(hash: String, now: Instant) {
        jdbc.update("insert into account_used_login_ids (hash, used_at) values (:h, :now)", MapSqlParameterSource().addValue("h", hash).addValue("now", dialect.instantParam(now.truncatedTo(java.time.temporal.ChronoUnit.DAYS))))
    }

    // 같은 아이디를 두 계정이 동시에 정하면 MySQL 이 유니크 위반을 기다리던 쪽들을 교착으로 되돌릴 수 있다 — 다시 해 보면 진 쪽은 TAKEN 이 된다 (LockRetry)
    override fun claimLoginId(id: String, loginId: String, hash: String, now: Instant): ClaimLoginIdResult = LockRetry.run { claimLoginIdOnce(id, loginId, hash, now) }

    private fun claimLoginIdOnce(id: String, loginId: String, hash: String, now: Instant): ClaimLoginIdResult =
        try {
            tx.execute {
                // 계정 행 락을 먼저 — 지우기 · 정지와 줄 서고, 상태 · 빈 칸 확인은 락을 잡은 뒤에 한다
                val row = jdbc.query("select status, login_id from accounts where id = :id for update", mapOf("id" to id)) { rs, _ -> rs.getString("status") to rs.getString("login_id") }.firstOrNull()
                when {
                    row == null || row.first == AccountStatus.ERASED.name -> ClaimLoginIdResult.NOT_FOUND
                    row.first != AccountStatus.ACTIVE.name -> ClaimLoginIdResult.NOT_ACTIVE
                    row.second != null -> ClaimLoginIdResult.ALREADY_SET
                    else -> {
                        insertUsedLoginId(hash, now)   // 쓰인 아이디면 여기서 유니크 위반
                        jdbc.update("update accounts set login_id = :login, updated_at = :now where id = :id", MapSqlParameterSource().addValue("login", loginId).addValue("now", dialect.instantParam(now)).addValue("id", id))
                        ClaimLoginIdResult.CLAIMED
                    }
                }
            } ?: ClaimLoginIdResult.NOT_FOUND
        } catch (_: DuplicateKeyException) {
            ClaimLoginIdResult.TAKEN   // 어느 유니크(열 · 해시)에 걸렸든 같은 답 — 살아 있는 아이디와 탈퇴한 아이디를 가르지 않는다
        }

    override fun findByIdentity(method: String, subject: String): Account? =
        jdbc.query(
            "select $ACCOUNT_COLUMNS_A from accounts a join account_identities i on i.account_id = a.id where i.method = :m and i.subject = :s",
            mapOf("m" to method, "s" to subject),
        ) { rs, _ -> rs.account(emptySet()) }.firstOrNull()?.let { withRoles(listOf(it)).single() }

    private fun one(sql: String, value: String): Account? =
        jdbc.query(sql, mapOf("v" to value)) { rs, _ -> rs.account(emptySet()) }.firstOrNull()?.let { withRoles(listOf(it)).single() }

    override fun update(id: String, patch: AccountPatch, now: Instant): Account? {
        val sets = mutableListOf("updated_at = :now")
        val p = MapSqlParameterSource().addValue("id", id).addValue("now", dialect.instantParam(now))
        patch.locale?.let { sets += "locale = :locale"; p.addValue("locale", it) }
        patch.timeZone?.let { sets += "time_zone = :tz"; p.addValue("tz", it) }
        patch.status?.let { sets += "status = :status"; p.addValue("status", it.name) }
        patch.lastLoginAt?.let { sets += "last_login_at = :lastLogin"; p.addValue("lastLogin", dialect.instantParam(it)) }
        if (patch.clearSuspendedReason) sets += "suspended_reason = null" else patch.suspendedReason?.let { sets += "suspended_reason = :suspended"; p.addValue("suspended", it) }
        if (patch.clearDeletion) sets += "deleted_at = null, purge_after = null" else {
            patch.deletedAt?.let { sets += "deleted_at = :deleted"; p.addValue("deleted", dialect.instantParam(it)) }
            patch.purgeAfter?.let { sets += "purge_after = :purge"; p.addValue("purge", dialect.instantParam(it)) }
        }
        if (patch.clearContactEmail) sets += "contact_email = null, contact_email_verified_at = null"
        else patch.contactEmail?.let { sets += "contact_email = :contact, contact_email_verified_at = :now"; p.addValue("contact", it) }
        if (patch.clearAvatar) sets += "avatar_key = null" else patch.avatarKey?.let { sets += "avatar_key = :avatar"; p.addValue("avatar", it) }
        // ERASED 행에는 아무것도 다시 쓰지 않는다 — 지운 뒤 도착한 옛 토큰의 프로필 갱신 · 지우기와 겹친 정지 해제가 개인정보나 상태를 되살리지 못하게
        // 지우기를 선점한 계정([claimErasure])의 상태는 바꾸지 않는다
        val n = jdbc.update("update accounts set ${sets.joinToString(", ")} where id = :id and status <> 'ERASED'" + if (patch.status != null) " and erase_claimed_at is null" else "", p)
        return if (n == 0) null else findById(id)
    }

    override fun setDisplayName(id: String, name: String, key: String, tag: String?, now: Instant): SetNameResult =
        LockRetry.run { setDisplayNameOnce(id, name, key, tag, now) }

    private fun setDisplayNameOnce(id: String, name: String, key: String, tag: String?, now: Instant): SetNameResult =
        try {
            val n = jdbc.update(
                "update accounts set display_name = :name, display_name_key = :key, display_tag = :tag, updated_at = :now where id = :id and status <> 'ERASED'",
                MapSqlParameterSource().addValue("name", name).addValue("key", key).addValue("tag", tag).addValue("now", dialect.instantParam(now)).addValue("id", id),
            )
            if (n == 0) SetNameResult.NOT_FOUND else SetNameResult.DONE
        } catch (_: DuplicateKeyException) {
            SetNameResult.TAKEN
        }

    override fun namesOf(ids: Collection<String>): Map<String, AccountName> =
        ids.toSet().chunked(NAMES_PER_STATEMENT).flatMap { chunk ->
            jdbc.query("select id, status, display_name, display_tag from accounts where id in (:ids)", mapOf("ids" to chunk)) { rs, _ ->
                AccountName(rs.getString("id"), AccountStatus.valueOf(rs.getString("status")), rs.getString("display_name"), rs.getString("display_tag"))
            }
        }.associateBy { it.id }

    override fun avatarKeysInUse(keys: Collection<String>): Set<String> =
        if (keys.isEmpty()) emptySet() else keys.toSet().chunked(NAMES_PER_STATEMENT).flatMapTo(mutableSetOf()) { chunk ->
            jdbc.query("select avatar_key from accounts where avatar_key in (:keys) and status <> 'ERASED'", mapOf("keys" to chunk)) { rs, _ -> rs.getString("avatar_key") }
        }

    override fun displayTagsOf(key: String): Set<String> =
        jdbc.query("select display_tag from accounts where display_name_key = :key and display_tag is not null", mapOf("key" to key)) { rs, _ -> rs.getString("display_tag") }.toSet()

    override fun markEmailVerified(id: String, now: Instant): Boolean =
        tx.execute {
            val email = jdbc.query("select email from accounts where id = :id for update", mapOf("id" to id)) { rs, _ -> rs.getString("email") }.firstOrNull()
                ?: return@execute false
            jdbc.update(
                "update accounts set email_verified = true, updated_at = :now, " +
                    "status = case when status = 'PENDING_VERIFICATION' then 'ACTIVE' else status end where id = :id",
                MapSqlParameterSource().addValue("now", dialect.instantParam(now)).addValue("id", id),
            )
            jdbc.update("update account_identities set verified = true where account_id = :id and subject = :email", mapOf("id" to id, "email" to email))
            true
        } ?: false

    override fun proveMailbox(id: String, now: Instant, proof: MailboxProof): Boolean =
        tx.execute {
            val row = jdbc.query("select email, email_verified from accounts where id = :id for update", mapOf("id" to id)) { rs, _ -> rs.getString("email") to rs.getBoolean("email_verified") }.firstOrNull()
                ?: return@execute false
            val email = row.first ?: return@execute false
            if (!row.second) {
                // 새 비밀번호를 정하면 옛 비밀번호 수단 행도 지운다(id 가 바뀐다) — 그 행의 id 를 들고 있던 남의 뒤늦은 갱신이 새 비밀번호를 덮지 못하게
                val dropPassword = if (proof.passwordSecret != null) " or method = :pw" else ""
                if (proof.keepIdentityIds.isEmpty()) jdbc.update("delete from account_identities where account_id = :id", mapOf("id" to id))
                else jdbc.update("delete from account_identities where account_id = :id and (id not in (:keep)$dropPassword)", mapOf("id" to id, "keep" to proof.keepIdentityIds, "pw" to SignInMethods.PASSWORD))
            }
            proof.passwordSecret?.let { secret ->
                val updated = jdbc.update(
                    "update account_identities set secret = :s, verified = true where account_id = :id and method = :m and subject = :email",
                    mapOf("s" to secret, "id" to id, "m" to SignInMethods.PASSWORD, "email" to email),
                )
                if (updated == 0) {
                    insertIdentity(Identity(requireNotNull(proof.newPasswordIdentityId) { "newPasswordIdentityId" }, id, SignInMethods.PASSWORD, email, true, secret = secret, createdAt = now))
                }
            }
            jdbc.update(
                "update accounts set email_verified = true, updated_at = :now, " +
                    "status = case when status = 'PENDING_VERIFICATION' then 'ACTIVE' else status end where id = :id",
                MapSqlParameterSource().addValue("now", dialect.instantParam(now)).addValue("id", id),
            )
            jdbc.update("update account_identities set verified = true where account_id = :id and subject = :email", mapOf("id" to id, "email" to email))
            // 증명과 **같은 트랜잭션**에서 이 계정의 열린 코드(이메일 변경 · 다시 인증 · 삭제 확인)와 이 주소의 가입 시도를 닫는다 — 증명 커밋과 정리 사이에 증명 전의 코드가 쓰일 틈이 없다
            jdbc.update(
                "delete from account_challenges where (account_id = :id and purpose in (:purposes)) or (purpose = :signUp and subject = :email)",
                mapOf("id" to id, "email" to email, "signUp" to ChallengePurposes.SIGN_UP, "purposes" to listOf(ChallengePurposes.EMAIL_CHANGE, ChallengePurposes.REAUTH, ChallengePurposes.DELETE_CONFIRM, ChallengePurposes.CONTACT_EMAIL)),
            )
            true
        } ?: false

    // 같은 주소로 두 계정이 동시에 바꾸면 MySQL 이 유니크 위반을 기다리던 쪽들을 교착으로 되돌릴 수 있다 — 다시 해 보면 진 쪽은 TAKEN 이 된다 (LockRetry)
    override fun changeEmail(id: String, newEmail: String, now: Instant, expectEmailVerified: Boolean?): ChangeEmailResult = LockRetry.run { changeEmailOnce(id, newEmail, now, expectEmailVerified) }

    private fun changeEmailOnce(id: String, newEmail: String, now: Instant, expectEmailVerified: Boolean?): ChangeEmailResult =
        try {
            tx.execute {
                val row = jdbc.query("select email, email_verified from accounts where id = :id and status <> 'ERASED' for update", mapOf("id" to id)) { rs, _ -> rs.getString("email") to rs.getBoolean("email_verified") }
                if (row.isEmpty()) return@execute ChangeEmailResult.NOT_FOUND
                // 계정 행 락 안에서 — 다시 인증이 본 확인 상태가 그 사이 메일함 증명으로 바뀌었다면 이 변경은 증명 **전에** 시작한 것이다
                if (expectEmailVerified != null && row.single().second != expectEmailVerified) return@execute ChangeEmailResult.STALE
                val old = row.single().first
                jdbc.update(
                    "update accounts set email = :new, email_verified = true, updated_at = :now where id = :id",
                    MapSqlParameterSource().addValue("new", newEmail).addValue("now", dialect.instantParam(now)).addValue("id", id),
                )
                if (old != null) {
                    jdbc.update("update account_identities set subject = :new, verified = true where account_id = :id and subject = :old", mapOf("new" to newEmail, "id" to id, "old" to old))
                }
                ChangeEmailResult.CHANGED
            } ?: ChangeEmailResult.NOT_FOUND
        } catch (_: DuplicateKeyException) {
            ChangeEmailResult.TAKEN
        }

    override fun grantRole(id: String, role: String, now: Instant): Boolean =
        try {
            tx.execute {
                // 계정 행을 잠가 지우기와 줄 세운다 — 지운 뒤에 역할이 뒤늦게 붙지 않는다
                val status = jdbc.query("select status from accounts where id = :id for update", mapOf("id" to id)) { rs, _ -> rs.getString(1) }.firstOrNull()
                if (status == null || status == AccountStatus.ERASED.name) false
                else jdbc.update("insert into account_roles (account_id, role) values (:a, :r)", mapOf("a" to id, "r" to role)) == 1
            } ?: false
        } catch (_: DataIntegrityViolationException) {
            false   // 이미 있다(PK)
        }

    override fun revokeRole(id: String, role: String, now: Instant): Boolean =
        jdbc.update("delete from account_roles where account_id = :a and role = :r", mapOf("a" to id, "r" to role)) == 1

    override fun revokeRoleFromAll(role: String, now: Instant): List<String> {
        val ids = jdbc.query("select account_id from account_roles where role = :r order by account_id for update", mapOf("r" to role)) { rs, _ -> rs.getString(1) }
        jdbc.update("delete from account_roles where role = :r", mapOf("r" to role))
        return ids
    }

    override fun countActiveWithRole(role: String): Long =
        jdbc.queryForObject(
            "select count(*) from accounts a join account_roles r on r.account_id = a.id where r.role = :role and a.status = 'ACTIVE'",
            mapOf("role" to role), Long::class.java,
        ) ?: 0

    override fun search(email: String?, status: AccountStatus?, page: Int, size: Int, loginId: String?): AccountPage {
        val where = mutableListOf<String>()
        val p = MapSqlParameterSource().addValue("limit", size).addValue("offset", page.toLong() * size)
        email?.let { where += "email like :pattern escape '!'"; p.addValue("pattern", "%" + it.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%") }
        loginId?.let { where += "login_id = :loginId"; p.addValue("loginId", it) }
        if (status == null) where += "status <> 'ERASED'" else { where += "status = :status"; p.addValue("status", status.name) }
        val clause = if (where.isEmpty()) "" else " where " + where.joinToString(" and ")
        val total = jdbc.queryForObject("select count(*) from accounts$clause", p, Long::class.java) ?: 0
        val items = jdbc.query("select $ACCOUNT_COLUMNS from accounts$clause order by created_at desc, id limit :limit offset :offset", p) { rs, _ -> rs.account(emptySet()) }
        return AccountPage(withRoles(items), total)
    }

    override fun dueForPurge(now: Instant, limit: Int): List<Account> =
        withRoles(
            jdbc.query(
                "select $ACCOUNT_COLUMNS from accounts where status = 'DELETED' and purge_after is not null and purge_after <= :now order by purge_after limit :limit",
                MapSqlParameterSource().addValue("now", dialect.instantParam(now)).addValue("limit", limit),
            ) { rs, _ -> rs.account(emptySet()) },
        )

    override fun purge(id: String, now: Instant, forced: Boolean): Boolean =
        tx.execute {
            val (email, _) = lockEligible(id, now, forced) ?: return@execute false
            scrub(id, email)
            // 로그인 수단 · 역할은 외래키로 같이 사라진다. 토큰 · 코드 · 감사 행은 외래키가 없어 [scrub] 가 지운 뒤다
            jdbc.update("delete from accounts where id = :id", mapOf("id" to id)) == 1
        } ?: false

    override fun erase(id: String, now: Instant, forced: Boolean): Boolean =
        tx.execute {
            val (email, _) = lockEligible(id, now, forced) ?: return@execute false
            val p = MapSqlParameterSource().addValue("id", id).addValue("now", dialect.instantParam(now))
            jdbc.update("delete from account_roles where account_id = :id", p)
            jdbc.update("delete from account_identities where account_id = :id", p)
            scrub(id, email)
            jdbc.update(
                "update accounts set email = null, email_verified = false, status = 'ERASED', display_name = null, display_name_key = null, display_tag = null, locale = null, time_zone = null, login_id = null, avatar_key = null, " +
                    "suspended_reason = null, last_login_at = null, contact_email = null, contact_email_verified_at = null, purge_after = null, erase_claimed_at = null, erased_at = :now, updated_at = :now where id = :id",
                p,
            )
            true
        } ?: false

    /** 계정 행 락 안에서 지울 조건(DELETED + 유예 끝남 · [forced] 면 SUSPENDED)을 다시 본다 — 되살리기(조건부 UPDATE)와 지우기 중 하나만 이긴다. 맞으면 (이메일, 상태) */
    private fun lockEligible(id: String, now: Instant, forced: Boolean): Pair<String?, String>? {
        val row = jdbc.query("select email, status, purge_after from accounts where id = :id for update", mapOf("id" to id)) { rs, _ ->
            Triple(rs.getString("email"), rs.getString("status"), dialect.readInstant(rs, "purge_after"))
        }.firstOrNull() ?: return null
        val (email, status, purgeAfter) = row
        val eligible = if (forced) status == AccountStatus.SUSPENDED.name else status == AccountStatus.DELETED.name && purgeAfter != null && !purgeAfter.isAfter(now)
        return if (eligible) email to status else null
    }

    /**
     * 계정에 걸린 개인정보 중 **외래키로 따라 지워지지 않는 것** — [erase] 와 [purge](`DELETE` 모드 · 운영자 지우기) 가 같이 쓴다:
     * 토큰은 주인(이메일)이 평문이다 — 계정 id 로 걸린 것과 그 주소로 걸린 것(재설정 · 매직 링크) 모두. 챌린지: 이메일 변경 · 다시 인증 · 삭제 확인 + 같은 주소의 가입 시도(IP 포함).
     * 감사 행은 사건(종류 · 시각 · 계정 id)만 남기고 IP · 상세를 비운다 (계정 id 가 없는 줄은 이 사람의 것으로 가려낼 수 없어 그대로다).
     */
    private fun scrub(id: String, email: String?) {
        val p = MapSqlParameterSource().addValue("id", id).addValue("email", email)
        jdbc.update("delete from account_tokens where account_id = :id" + if (email != null) " or subject = :email" else "", p)
        jdbc.update("delete from account_challenges where account_id = :id" + if (email != null) " or subject = :email" else "", p)
        jdbc.update("update account_audit set ip = null, detail = null where account_id = :id", p)
    }

    override fun claimErasure(id: String, now: Instant, forced: Boolean): Boolean =
        tx.execute {
            lockEligible(id, now, forced) ?: return@execute false
            jdbc.update("update accounts set erase_claimed_at = :now where id = :id", MapSqlParameterSource().addValue("id", id).addValue("now", dialect.instantParam(now))) == 1
        } ?: false

    override fun releaseErasureClaim(id: String): Boolean =
        jdbc.update("update accounts set erase_claimed_at = null where id = :id and status <> 'ERASED' and erase_claimed_at is not null", mapOf("id" to id)) == 1

    override fun restore(id: String, status: AccountStatus, now: Instant): Boolean =
        jdbc.update(
            "update accounts set status = :status, deleted_at = null, purge_after = null, updated_at = :now " +
                "where id = :id and status = 'DELETED' and purge_after is not null and purge_after > :now and erase_claimed_at is null",
            MapSqlParameterSource().addValue("id", id).addValue("status", status.name).addValue("now", dialect.instantParam(now)),
        ) == 1

    override fun updateUnlessLast(id: String, patch: AccountPatch, now: Instant, guardRole: String): GuardedResult =
        tx.execute {
            val holders = lockActiveHolders(guardRole)
            if (jdbc.query("select id from accounts where id = :id and status <> 'ERASED'", mapOf("id" to id)) { rs, _ -> rs.getString(1) }.isEmpty()) return@execute GuardedResult.NOT_FOUND
            val leavesActive = patch.status != null && patch.status != AccountStatus.ACTIVE
            if (leavesActive && id in holders && holders.size <= 1) return@execute GuardedResult.LAST
            if (update(id, patch, now) == null) GuardedResult.NOT_FOUND else GuardedResult.DONE
        } ?: GuardedResult.NOT_FOUND

    override fun revokeRoleUnlessLast(id: String, role: String, now: Instant): GuardedResult =
        tx.execute {
            val holders = lockActiveHolders(role)
            val has = jdbc.queryForObject("select count(*) from account_roles where account_id = :a and role = :r", mapOf("a" to id, "r" to role), Int::class.java) ?: 0
            if (has == 0) return@execute GuardedResult.NOT_FOUND
            if (id in holders && holders.size <= 1) return@execute GuardedResult.LAST
            jdbc.update("delete from account_roles where account_id = :a and role = :r", mapOf("a" to id, "r" to role))
            GuardedResult.DONE
        } ?: GuardedResult.NOT_FOUND

    /** [role] 의 ACTIVE 보유자 행을 id 순서로 잠근다 — 보호 연산끼리 같은 순서로 잠가 교착 없이 줄 세운다 */
    private fun lockActiveHolders(role: String): Set<String> =
        jdbc.query(
            "select a.id from accounts a join account_roles r on r.account_id = a.id where r.role = :role and a.status = 'ACTIVE' order by a.id for update",
            mapOf("role" to role),
        ) { rs, _ -> rs.getString(1) }.toSet()

    // ---- identities

    override fun addIdentity(identity: Identity): Boolean =
        try {
            tx.execute {
                // 계정 행 락 안에서 — 지우기와 줄 서고, 지운 행에는 수단이 붙지 않는다
                val status = jdbc.query("select status from accounts where id = :id for update", mapOf("id" to identity.accountId)) { rs, _ -> rs.getString(1) }.firstOrNull()
                if (status == null || status == AccountStatus.ERASED.name) false else { insertIdentity(identity); true }
            } ?: false
        } catch (_: DataIntegrityViolationException) { false }

    override fun addIdentityIfEmailVerified(identity: Identity, expectEmailVerified: Boolean?): AddIdentityResult =
        try {
            tx.execute {
                // 계정 행 락을 먼저 — 메일함 증명 트랜잭션(같은 행 락)이 끝날 때까지 기다린 뒤 증명 뒤의 상태를 본다
                val row = jdbc.query("select email_verified, status from accounts where id = :id and status <> 'ERASED' for update", mapOf("id" to identity.accountId)) { rs, _ -> rs.getBoolean(1) to rs.getString(2) }.firstOrNull()
                when {
                    row == null || (expectEmailVerified != null && row.first != expectEmailVerified) -> AddIdentityResult.STALE
                    // 상태 · "방법당 하나" 는 계정 행 락을 잡은 **뒤에** 본다 — 확인과 쓰기 사이에 정지 · 같은 방법의 다른 연결이 끼어들지 못한다
                    row.second != AccountStatus.ACTIVE.name -> AddIdentityResult.NOT_ACTIVE
                    (jdbc.queryForObject("select count(*) from account_identities where account_id = :a and method = :m", mapOf("a" to identity.accountId, "m" to identity.method), Int::class.java) ?: 0) > 0 -> AddIdentityResult.METHOD_EXISTS
                    else -> { insertIdentity(identity); AddIdentityResult.ADDED }
                }
            } ?: AddIdentityResult.STALE
        } catch (_: DataIntegrityViolationException) {
            AddIdentityResult.DUPLICATE
        }

    private fun insertIdentity(i: Identity) {
        jdbc.update(
            """
            insert into account_identities (id, account_id, method, subject, verified, secret, metadata, created_at, last_used_at)
            values (:id, :account, :method, :subject, :verified, :secret, :metadata, :created, :lastUsed)
            """.trimIndent(),
            MapSqlParameterSource().addValue("id", i.id).addValue("account", i.accountId).addValue("method", i.method).addValue("subject", i.subject)
                .addValue("verified", i.verified).addValue("secret", i.secret).addValue("metadata", i.metadata)
                .addValue("created", dialect.instantParam(i.createdAt)).addValue("lastUsed", dialect.instantParam(i.lastUsedAt)),
        )
    }

    override fun findIdentity(method: String, subject: String): Identity? =
        jdbc.query("select $IDENTITY_COLUMNS from account_identities where method = :m and subject = :s", mapOf("m" to method, "s" to subject)) { rs, _ -> rs.identity() }.firstOrNull()

    override fun findIdentityById(id: String): Identity? =
        jdbc.query("select $IDENTITY_COLUMNS from account_identities where id = :id", mapOf("id" to id)) { rs, _ -> rs.identity() }.firstOrNull()

    override fun identitiesOf(accountId: String): List<Identity> =
        jdbc.query("select $IDENTITY_COLUMNS from account_identities where account_id = :a order by created_at, id", mapOf("a" to accountId)) { rs, _ -> rs.identity() }

    override fun removeIdentity(accountId: String, identityId: String): Boolean =
        jdbc.update("delete from account_identities where id = :id and account_id = :a", mapOf("id" to identityId, "a" to accountId)) == 1

    override fun removeIdentityUnlessLast(accountId: String, identityId: String, credentialMethods: Collection<String>): RemoveIdentityResult =
        tx.execute {
            // 계정 행을 잠가 같은 계정의 동시 해제를 줄 세운다 — 둘 다 "다른 게 남아 있다" 고 보고 둘 다 지우는 일이 없다
            val status = jdbc.query("select status from accounts where id = :a for update", mapOf("a" to accountId)) { rs, _ -> rs.getString(1) }.firstOrNull() ?: return@execute RemoveIdentityResult.NOT_FOUND
            val method = jdbc.query("select method from account_identities where id = :id and account_id = :a", mapOf("id" to identityId, "a" to accountId)) { rs, _ -> rs.getString(1) }.firstOrNull()
                ?: return@execute RemoveIdentityResult.NOT_FOUND
            // 정지 · 탈퇴 유예 계정은 남은 토큰으로 수단을 끊지 못한다 — 계정 행 락 안에서 본다 (정지가 이 확인과 삭제 사이에 끼어들지 못한다)
            if (status != AccountStatus.ACTIVE.name) return@execute RemoveIdentityResult.NOT_ACTIVE
            val others = if (credentialMethods.isEmpty()) 0 else jdbc.queryForObject(
                "select count(*) from account_identities where account_id = :a and id <> :id and method in (:methods)",
                mapOf("a" to accountId, "id" to identityId, "methods" to credentialMethods), Int::class.java,
            ) ?: 0
            if (method in credentialMethods && others == 0) return@execute RemoveIdentityResult.LAST
            jdbc.update("delete from account_identities where id = :id", mapOf("id" to identityId))
            RemoveIdentityResult.REMOVED
        } ?: RemoveIdentityResult.NOT_FOUND

    override fun updateIdentitySecret(identityId: String, secret: String?, expectedSecret: String?): Boolean =
        jdbc.update(
            "update account_identities set secret = :s where id = :id" + (if (expectedSecret != null) " and secret = :old" else ""),
            MapSqlParameterSource().addValue("s", secret).addValue("id", identityId).addValue("old", expectedSecret),
        ) == 1

    override fun touchIdentity(identityId: String, now: Instant) {
        jdbc.update("update account_identities set last_used_at = :now where id = :id", MapSqlParameterSource().addValue("now", dialect.instantParam(now)).addValue("id", identityId))
    }

    // ---- mapping

    private fun withRoles(accounts: List<Account>): List<Account> {
        if (accounts.isEmpty()) return accounts
        val roles = HashMap<String, MutableSet<String>>()
        jdbc.query("select account_id, role from account_roles where account_id in (:ids)", mapOf("ids" to accounts.map { it.id })) { rs ->
            roles.getOrPut(rs.getString("account_id")) { linkedSetOf() }.add(rs.getString("role"))
        }
        return accounts.map { it.copy(roles = roles[it.id] ?: emptySet()) }
    }

    private fun ResultSet.account(roles: Set<String>) = Account(
        id = getString("id"), email = getString("email"), emailVerified = getBoolean("email_verified"), status = AccountStatus.valueOf(getString("status")), roles = roles,
        displayName = getString("display_name"), displayNameKey = getString("display_name_key"), displayTag = getString("display_tag"), locale = getString("locale"), timeZone = getString("time_zone"),
        createdAt = dialect.readInstant(this, "created_at")!!, updatedAt = dialect.readInstant(this, "updated_at")!!, lastLoginAt = dialect.readInstant(this, "last_login_at"),
        suspendedReason = getString("suspended_reason"), deletedAt = dialect.readInstant(this, "deleted_at"), purgeAfter = dialect.readInstant(this, "purge_after"),
        erasedAt = dialect.readInstant(this, "erased_at"), contactEmail = getString("contact_email"), loginId = getString("login_id"),
        avatarKey = getString("avatar_key"),
    )

    private fun ResultSet.identity() = Identity(
        id = getString("id"), accountId = getString("account_id"), method = getString("method"), subject = getString("subject"), verified = getBoolean("verified"),
        secret = getString("secret"), metadata = getString("metadata"), createdAt = dialect.readInstant(this, "created_at")!!, lastUsedAt = dialect.readInstant(this, "last_used_at"),
    )

    private companion object {
        /** `in (…)` 한 문장에 싣는 id 수 — 보통은 한 문장이고, 아주 큰 스레드만 덩어리로 나눈다 (PostgreSQL 바인드 한도 32767) */
        const val NAMES_PER_STATEMENT = 2000
    }
}
