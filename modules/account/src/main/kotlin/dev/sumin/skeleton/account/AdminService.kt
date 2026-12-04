package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.events.AccountEventType
import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.authz.ALL_PERMISSIONS
import dev.sumin.skeleton.common.authz.NoOpOperatorAuditLog
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog

/**
 * 운영자 연산 — 호출자가 권한을 가졌는지는 HTTP 층(`OperatorAccess`)이 본다. 여기서는 사고를 막는 규칙(자기 정지 · 마지막 전권 · 정의된 역할만 · 권한 상승 막기)만.
 */
class AdminService(private val core: AccountCore, private val audit: OperatorAuditLog = NoOpOperatorAuditLog()) {
    private val roles get() = core.roles
    private val adminRole get() = core.superRole

    /** 응답에 `loginId` 키를 싣는가 — `skeleton.account.login-id.enabled` */
    val loginIdEnabled get() = core.props.loginId.enabled

    /** [loginId] 는 정확히 일치만(조각 검색 없음) — [LoginIds.normalize] 한 뒤 비교한다. 아이디 기능이 꺼진 앱에서는 읽지 않는다. 검색한 값은 어디에도 남기지 않는다(이벤트 · 로그 없음) */
    fun search(email: String?, status: AccountStatus?, page: Int, size: Int, loginId: String? = null): AccountPage =
        core.accounts.search(
            email?.let(Emails::normalize)?.takeIf { it.isNotEmpty() }, status, page.coerceAtLeast(0), size.coerceIn(1, 100),
            loginId?.takeIf { loginIdEnabled }?.let(LoginIds::normalize)?.takeIf { it.isNotEmpty() },
        )

    fun get(id: String): Account = core.accounts.findById(id) ?: throw AccountException(AccountErrorCode.NOT_FOUND)

    /** 지워진 계정에는 아무것도 못 한다 (읽기만) — 없는 계정(404)과 구별되는 410 으로 */
    private fun live(id: String): Account = get(id).also { if (it.status == AccountStatus.ERASED) throw AccountException(AccountErrorCode.ERASED) }

    fun suspend(actorId: String, targetId: String, reason: String?, actorPermissions: Set<String>) {
        core.requireCanManage(targetId, actorPermissions)
        if (actorId == targetId) throw AccountException(AccountErrorCode.SELF_ACTION_FORBIDDEN)
        val target = live(targetId)   // 탈퇴 유예 중인 계정도 정지할 수 있다 — 유예가 끝나도 지워지지 않고 박제된다
        if (target.status == AccountStatus.SUSPENDED) return
        when (core.accounts.updateUnlessLast(targetId, AccountPatch(status = AccountStatus.SUSPENDED, suspendedReason = reason?.take(200)), core.time.now(), adminRole)) {
            GuardedResult.LAST -> throw AccountException(AccountErrorCode.LAST_ADMIN)
            GuardedResult.NOT_FOUND -> throw notApplied(targetId)
            GuardedResult.DONE -> Unit
        }
        core.sessions()?.revokeAll(targetId, null)
        core.events.publish(AccountEventType.ACCOUNT_SUSPENDED, targetId, detail = mapOf("by" to actorId))
    }

    fun unsuspend(actorId: String, targetId: String, actorPermissions: Set<String>) {
        core.requireCanManage(targetId, actorPermissions)
        val target = get(targetId)
        if (target.status != AccountStatus.SUSPENDED) return
        val now = core.time.now()
        // 저장소가 거절하면(지우기를 선점했거나 그 사이 지워졌다) 풀리지 않았다 — 204 도 이벤트도 내지 않는다
        val applied = if (target.deletedAt != null) {
            // 탈퇴하려던 계정이 정지됐었다 — 정지를 풀면 탈퇴가 이어진다. 유예는 새로 (잘못된 정지였다면 그 사이 복구할 수 있게)
            val purgeAfter = maxOf(target.purgeAfter ?: now, now.plus(core.props.deletion.grace))
            core.accounts.update(targetId, AccountPatch(status = AccountStatus.DELETED, purgeAfter = purgeAfter, clearSuspendedReason = true), now)
        } else {
            core.accounts.update(targetId, AccountPatch(status = core.reopenedStatus(target), clearSuspendedReason = true), now)
        }
        if (applied == null) throw notApplied(targetId)
        core.events.publish(AccountEventType.ACCOUNT_UNSUSPENDED, targetId, detail = mapOf("by" to actorId))
    }

    /** 삭제 유예 안의 계정을 되살린다. 이미 지워졌으면(행이 없다) NOT_FOUND */
    fun restore(actorId: String, targetId: String, actorPermissions: Set<String>) {
        core.requireCanManage(targetId, actorPermissions)
        val target = live(targetId)
        if (target.status != AccountStatus.DELETED) throw AccountException(AccountErrorCode.NOT_FOUND)
        // 유예가 끝났으면 되살릴 수 없다 — 지우기와 되살리기 중 하나만 이긴다 (저장소가 한 문장으로 판정한다)
        if (!core.accounts.restore(targetId, core.reopenedStatus(target), core.time.now())) throw AccountException(AccountErrorCode.NOT_FOUND)
        core.events.publish(AccountEventType.ACCOUNT_RESTORED, targetId, detail = mapOf("by" to actorId))
    }

    /**
     * 운영자가 이메일 · 비밀번호 계정을 하나 만든다 — 이메일은 확인된 것으로 친다(메일을 보내지 않는다), 역할은 `default-roles`. 입력 검사는 가입과 같다(주소 모양 · 비밀번호 규칙).
     * 이미 있거나 차단된 주소는 409 `ACCOUNT.EMAIL_TAKEN`. 호출자 권한은 HTTP 층이 본다. 두 포트([PasswordCredentials] · [PasswordRules])가 없으면 호출할 수 없다 — 그 경우 HTTP 경로 자체가 없다.
     */
    fun createAccount(actorId: String, rawEmail: String, password: String): Account {
        val credentials = checkNotNull(core.passwords()) { "createAccount needs a PasswordCredentials bean" }
        val rules = checkNotNull(core.passwordRules()) { "createAccount needs a PasswordRules bean" }
        val email = Emails.normalize(rawEmail)
        if (!Emails.plausible(email)) throw ApplicationException("Invalid email", PlatformErrorCode.VALIDATION_FAILED)
        val violations = rules.check(password, email)
        if (violations.isNotEmpty()) throw PasswordPolicyException(violations)
        if (core.accountByEmail(email) != null || core.blocks.blocked(email)) throw AccountException(AccountErrorCode.EMAIL_TAKEN)
        val now = core.time.now()
        val base = Account(
            id = core.newAccountId(), email = email, emailVerified = true, status = AccountStatus.ACTIVE, roles = core.props.defaultRoles,
            displayName = null, locale = null, timeZone = null, createdAt = now, updatedAt = now,
        )
        val identity = Identity(core.newIdentityId(), base.id, SignInMethods.PASSWORD, email, true, secret = credentials.hash(password), createdAt = now)
        val result = core.insertNamed(base, listOf(identity), null, strict = true) { account ->
            core.atomic.run {
                core.accounts.insert(account, listOf(identity), null).also { inserted ->
                    if (inserted) audit.record(OperatorAction(actorId, "account.account.created", "account", account.id))
                }
            }
        }
        if (result.outcome != AccountCore.NamedInsert.INSERTED) throw AccountException(AccountErrorCode.EMAIL_TAKEN)
        core.events.publish(AccountEventType.ACCOUNT_CREATED_BY_ADMIN, result.account.id, detail = mapOf("by" to actorId))
        return result.account
    }

    fun listBlocks(page: Int, size: Int): AccountBlockPage = core.blocks.list(page, size)

    fun removeBlock(actorId: String, blockId: Long) {
        if (!core.blocks.remove(blockId)) throw AccountException(AccountErrorCode.NOT_FOUND)
        core.events.publish(AccountEventType.REGISTRATION_BLOCK_REMOVED, null, detail = mapOf("by" to actorId, "block" to blockId.toString()))
    }

    /**
     * [actorPermissions] 는 호출자의 권한(전권이면 `*`). 정의되지 않은 역할은 400 `ACCOUNT.ROLE_UNKNOWN`(기본 역할 `default-roles` 는 정의된 것으로 친다),
     * 주려는 역할의 권한이 호출자 권한의 부분집합이 아니면 403 `ACCOUNT.ROLE_ESCALATION`.
     */
    /** 줄 수 있는 역할 — 정의된 역할(매핑의 키)과 기본 역할(`default-roles`, 권한 없으면 `[]`) 및 그 권한. 자기 권한 밖 역할도 나오고, 부여가 [AccountErrorCode.ROLE_ESCALATION] 으로 막는다 */
    fun assignableRoles(): List<Pair<String, List<String>>> =
        roles().let { source -> (source.definedRoles() + core.props.defaultRoles).sorted().map { it to source.permissionsOf(it).sorted() } }

    fun grantRole(actorId: String, targetId: String, role: String, actorPermissions: Set<String>) {
        validRole(role)
        val source = roles()
        if (role !in source.definedRoles() && role !in core.props.defaultRoles) throw AccountException(AccountErrorCode.ROLE_UNKNOWN)
        requireWithin(role, actorPermissions)
        // 한 트랜잭션 안에서 역할 줄을 먼저 잠근다(표가 있는 구현만) — 역할을 지우는 쪽과 줄 세워, 지운 역할이 계정에 남지 않게. 자동 커밋이면 잠금이 바로 풀리므로 `core.atomic` 이 진짜 트랜잭션이어야 한다(account-jdbc)
        val granted = core.atomic.run {
            if (source.lockForGrant(role) == false && role !in core.props.defaultRoles) throw AccountException(AccountErrorCode.ROLE_UNKNOWN)
            if (live(targetId).status == AccountStatus.DELETED) throw AccountException(AccountErrorCode.NOT_FOUND)
            core.accounts.grantRole(targetId, role, core.time.now())
        }
        if (granted) core.events.publish(AccountEventType.ROLE_GRANTED, targetId, detail = mapOf("role" to role, "by" to actorId))
    }

    /** 회수도 부여와 같은 상승 검사 — 자기 권한 밖의 권한을 가진 역할은 회수도 403 `ACCOUNT.ROLE_ESCALATION` (높은 권한은 그 이상이 다룬다). 이미 정의에서 빠진 역할은 권한이 없으므로 누구나 회수할 수 있다 */
    fun revokeRole(actorId: String, targetId: String, role: String, actorPermissions: Set<String>) {
        validRole(role)
        requireWithin(role, actorPermissions)
        get(targetId)
        val revoked = if (role == adminRole) {
            when (core.accounts.revokeRoleUnlessLast(targetId, role, core.time.now())) {
                GuardedResult.LAST -> throw AccountException(AccountErrorCode.LAST_ADMIN)
                GuardedResult.DONE -> true
                GuardedResult.NOT_FOUND -> false
            }
        } else {
            core.accounts.revokeRole(targetId, role, core.time.now())
        }
        if (revoked) core.events.publish(AccountEventType.ROLE_REVOKED, targetId, detail = mapOf("role" to role, "by" to actorId))
    }

    /** 저장소가 상태 변경을 거절했다 — 지우기가 선점했거나(409, 지우기를 다시 부르면 끝난다) 이미 지워졌거나(410) 계정이 없다(404) */
    private fun notApplied(id: String): AccountException = AccountException(
        when (core.accounts.findById(id)?.status) {
            null -> AccountErrorCode.NOT_FOUND
            AccountStatus.ERASED -> AccountErrorCode.ERASED
            else -> AccountErrorCode.ERASURE_IN_PROGRESS
        },
    )

    private fun requireWithin(role: String, actorPermissions: Set<String>) {
        if (ALL_PERMISSIONS !in actorPermissions && !actorPermissions.containsAll(roles().permissionsOf(role))) {
            throw AccountException(AccountErrorCode.ROLE_ESCALATION)
        }
    }

    private fun validRole(role: String) {
        if (!ROLE.matches(role)) throw ApplicationException("Invalid role name", PlatformErrorCode.VALIDATION_FAILED)
    }

    private companion object { val ROLE = Regex("^[A-Z][A-Z0-9_]{1,31}$") }
}
