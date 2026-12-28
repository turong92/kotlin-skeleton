package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.abuse.RateLimitedException
import dev.sumin.skeleton.account.challenge.ChallengePurposes
import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.AccountTombstone
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.account.events.AccountEventType
import dev.sumin.skeleton.account.mail.AccountMail
import dev.sumin.skeleton.account.mail.MailKind
import dev.sumin.skeleton.account.token.TokenPurposes
import java.time.Duration
import java.time.Instant
import org.slf4j.LoggerFactory

/**
 * 계정 삭제 요청 — **다시 인증**해야 한다(비밀번호가 있으면 비밀번호, 없으면 메일로 받은 6자리 코드 · 주소가 없으면 소셜 코드.
 * `deletion.social-reauth=true` 인 앱에서는 주소가 있어도 연결된 제공자의 새 소셜 코드, 또는 그 소셜 증명을 먼저 확인해 받은 1회용 삭제 표 [issueTicket]).
 * 요청하면 곧바로 로그인이 막히고(DELETED, 세션 닫힘) 데이터는 `deletion.grace` 뒤에야 지워진다 ([AccountPurgeService]).
 * 그 사이 관리자는 복구할 수 있다.
 */
class DeletionService(private val core: AccountCore) {
    private companion object { val TICKET_TTL: Duration = Duration.ofMinutes(5) }

    /** 비밀번호가 없는 계정이 쓸 6자리 확인 코드를 메일로 보낸다 — 요청한 세션에서만 쓸 수 있다 (주소가 없으면 조용히, [CodeWindow] 는 같은 계산) */
    fun requestConfirmation(accountId: String, sessionId: String?): CodeWindow {
        val account = core.accounts.findById(accountId) ?: throw AccountException(AccountErrorCode.NOT_FOUND)
        if (account.status == AccountStatus.SUSPENDED) throw AccountException(AccountErrorCode.SUSPENDED_CANNOT_DELETE)
        val c = core.props.deletion
        val e = core.props.emailChange
        val a = core.limits.acquire("delete-confirmation:account", accountId, e.perAccount, e.perAccountWindow)
        if (!a.allowed) throw RateLimitedException(a.retryAfterSeconds)
        val window = core.codeWindow(c.confirmationTtl)
        val email = account.email ?: return window
        val opened = core.challenges.open(ChallengePurposes.DELETE_CONFIRM, accountId, c.confirmationTtl, core.props.verification.maxAttempts, accountId = accountId, sessionId = sessionId)
        core.tasks.run("delete-confirmation") {
            core.mailer.send(AccountMail(MailKind.DELETE_CODE, email, account.locale, vars = mapOf("code" to opened.code, "minutes" to c.confirmationTtl.toMinutes().toString())))
        }
        return window
    }

    /**
     * 소셜 재인증만 **먼저** 확인하고 삭제 표를 낸다 — 아무것도 지우지 않는다. 앱은 확인이 통과한 **뒤에** 자기 쪽 정리를 하고 표로 [delete] 를 부른다
     * (자기 데이터를 먼저 지웠는데 재인증이 실패해 반쪽 상태가 되지 않게). 정지 · 막는 이유 · 마지막 관리자는 여기서 미리 거절하고, 그때는 소셜 코드를 쓰지 않는다.
     * 표는 계정 + 세션에 묶이고(세션 id 가 없는 호출이면 계정에만) [TICKET_TTL] 뒤 죽으며 성공한 [delete] 에서만 쓰인다. 다시 받으면 앞의 표는 닫힌다.
     * `deletion.social-reauth=false`(기본)면 이 길은 없다 — `404 COMMON.NOT_FOUND`. 비밀번호가 있는 계정은 `REAUTH_FAILED`.
     */
    fun issueTicket(accountId: String, social: SocialReauth, sessionId: String?): DeletionTicket {
        if (!core.props.deletion.socialReauth) throw ApplicationException("Not found", PlatformErrorCode.NOT_FOUND)   // 꺼진 앱에는 이 길이 없다
        val account = core.accounts.findById(accountId) ?: throw AccountException(AccountErrorCode.NOT_FOUND)
        if (account.status == AccountStatus.DELETED) throw AccountException(AccountErrorCode.NOT_FOUND)
        if (account.status == AccountStatus.SUSPENDED) throw AccountException(AccountErrorCode.SUSPENDED_CANNOT_DELETE)
        requireNoBlockers(accountId)
        if (account.status == AccountStatus.ACTIVE && core.superRole in account.roles && core.accounts.countActiveWithRole(core.superRole) <= 1) throw AccountException(AccountErrorCode.LAST_ADMIN)
        requireReauthAllowance(accountId)
        Reauth(core).check(account, ReauthInput(social = social), sessionId, ChallengePurposes.DELETE_CONFIRM, AccountErrorCode.REAUTH_FAILED, socialInsteadOfCode = true).commit()
        val raw = core.tokens.issue(TokenPurposes.DELETION_TICKET, accountId, accountId, TICKET_TTL, payload = sessionId.orEmpty())
        return DeletionTicket(raw, core.time.now().plus(TICKET_TTL))
    }

    /** 삭제를 예약하고 지워질 시각을 돌려준다. 이미 삭제 중이면 같은 시각(유예를 늘리지 않는다). [ReauthInput.deletionTicket] 이 있으면 다른 증명보다 먼저 본다 */
    fun delete(accountId: String, input: ReauthInput, sessionId: String?): Instant {
        val account = core.accounts.findById(accountId) ?: throw AccountException(AccountErrorCode.NOT_FOUND)
        if (account.status == AccountStatus.DELETED) return account.purgeAfter ?: core.time.now()
        if (account.status == AccountStatus.SUSPENDED) throw AccountException(AccountErrorCode.SUSPENDED_CANNOT_DELETE)   // 정지는 박제 — 탈퇴로 빠져나가지 못한다
        requireNoBlockers(accountId)   // 다시 인증을 시키기 전에 — 어차피 막힐 일에 비밀번호를 치게 하지 않는다
        requireReauthAllowance(accountId)
        val proof = input.deletionTicket?.let { ticketProof(accountId, it, sessionId) }
            ?: Reauth(core).check(account, input, sessionId, ChallengePurposes.DELETE_CONFIRM, AccountErrorCode.REAUTH_FAILED, socialInsteadOfCode = core.props.deletion.socialReauth)

        val now = core.time.now()
        val purgeAfter = now.plus(core.props.deletion.grace)
        // 증명 쓰기 · 상태 바꾸기 · 세션 닫기는 한 트랜잭션 — 증명을 먼저 조건부로 쓰고(그 사이 만료 · 재발급이면 REAUTH_FAILED, 아무것도 안 바뀐다),
        // 뒤 단계가 거절되면(마지막 관리자 · 세션 닫기 실패) 쓴 것도 되돌려져 증명이 살아난다. 메일 · 계정 이벤트는 커밋 뒤에 낸다
        // (예외: 트랜잭션 안의 revokeAll 이 내는 세션 닫기 이벤트는 커밋 전에 나간다 — 받는 쪽은 되돌려질 수 있다고 보고 멱등하게 짠다).
        core.atomic.run {
            proof.commit()
            when (core.accounts.updateUnlessLast(accountId, AccountPatch(status = AccountStatus.DELETED, deletedAt = now, purgeAfter = purgeAfter), now, core.superRole)) {
                GuardedResult.LAST -> throw AccountException(AccountErrorCode.LAST_ADMIN)
                GuardedResult.NOT_FOUND -> throw AccountException(AccountErrorCode.NOT_FOUND)
                GuardedResult.DONE -> Unit
            }
            core.sessions()?.revokeAll(accountId, null)
        }
        account.email?.let { core.mailer.send(AccountMail(MailKind.DELETION_SCHEDULED, it, account.locale, vars = mapOf("days" to core.props.deletion.grace.toDays().toString()))) }
        core.events.publish(AccountEventType.DELETION_SCHEDULED, accountId, detail = mapOf("purgeAfter" to purgeAfter.toString()))
        return purgeAfter
    }

    private fun requireReauthAllowance(accountId: String) {
        val login = core.props.login
        val allowance = core.limits.acquire("reauth:account", accountId, login.perAccount, login.window)
        if (!allowance.allowed) throw RateLimitedException(allowance.retryAfterSeconds)
    }

    /** 표가 이 계정 + 이 세션의 것이고 살아 있으면 통과 — 쓰는 것(`commit`)은 삭제 트랜잭션 안에서 (정책 거절이 표를 태우지 않게). 아니면 REAUTH_FAILED */
    private fun ticketProof(accountId: String, raw: String, sessionId: String?): Reauth.Proof {
        val grant = core.tokens.peek(TokenPurposes.DELETION_TICKET, raw)
        if (grant == null || grant.accountId != accountId || grant.payload != sessionId.orEmpty()) throw AccountException(AccountErrorCode.REAUTH_FAILED)
        return Reauth.Proof { if (core.tokens.consume(TokenPurposes.DELETION_TICKET, raw) == null) throw AccountException(AccountErrorCode.REAUTH_FAILED) }
    }

    /** 다른 모듈의 [dev.sumin.skeleton.common.account.AccountDeletionCheck] 를 모두 모아 하나라도 막으면 `409 ACCOUNT.DELETION_BLOCKED` (`data.blockers`) */
    private fun requireNoBlockers(accountId: String) {
        val blockers = core.deletionChecks().flatMap { it.blockers(accountId) }
        if (blockers.isEmpty()) return
        throw AccountException(
            AccountErrorCode.DELETION_BLOCKED,
            data = mapOf("blockers" to blockers.map { mapOf("module" to it.module, "code" to it.code, "refs" to it.refs) }),
        )
    }

    /**
     * 탈퇴 취소 (`deletion.self-restore`) — 로그인에 성공한 주인이 받은 한 번 쓰는 토큰으로 계정을 ACTIVE(미확인 이메일이면 PENDING_VERIFICATION)로 되돌린다.
     * 토큰이 없거나 · 만료 · 이미 씀 · 다른 용도 · 유예가 끝남 · 그 사이 정지됨이면 모두 [AccountErrorCode.TOKEN_INVALID] 하나다. 주소당 시도 수를 센다.
     * 돌려받은 [AuthAccount] 로 호출자가 보통 토큰을 발급한다.
     */
    fun cancel(restoreToken: String, ip: String?, ipKey: String? = ip): dev.sumin.skeleton.auth.account.AuthAccount = cancelWithMethod(restoreToken, ip, ipKey).auth

    /** [cancel] + 취소 토큰을 만든 로그인의 수단 코드 — 호출자가 취소 뒤 로그인을 그 수단으로 기록한다 */
    fun cancelWithMethod(
        restoreToken: String, ip: String?, ipKey: String? = ip,
        /** 이 계정에 2단계가 켜져 있나 - 켜져 있는데 토큰에 「2단계 통과」 표지가 없으면 취소하지 않는다(비밀번호만으로 탈퇴 예약이 풀리지 않게) */
        secondFactorEnrolled: (dev.sumin.skeleton.auth.account.AuthAccount) -> Boolean = { false },
    ): DeletionCancelled {
        ipKey?.let {
            val l = core.props.login
            val a = core.limits.acquire("delete-cancel:ip", it, l.perIp, l.window)
            if (!a.allowed) throw RateLimitedException(a.retryAfterSeconds)
        }
        if (!core.props.deletion.selfRestore) throw AccountException(AccountErrorCode.TOKEN_INVALID)
        val grant = core.tokens.consume(TokenPurposes.DELETION_RESTORE, restoreToken) ?: throw AccountException(AccountErrorCode.TOKEN_INVALID)
        val account = grant.accountId?.let(core.accounts::findById) ?: throw AccountException(AccountErrorCode.TOKEN_INVALID)
        val passed = grant.payload?.endsWith(AccountAuthRepository.SECOND_FACTOR_MARK) == true
        if (!passed && AccountAuthRepository(core).toAuth(account)?.let(secondFactorEnrolled) == true) throw AccountException(AccountErrorCode.TOKEN_INVALID)
        val now = core.time.now()
        val reopened = core.reopenedStatus(account)
        // 조건부 갱신 한 문장: DELETED 이고 유예가 안 끝났을 때만 — 정지 · 지움과 동시에 둘 다 이기지 못한다
        if (!core.accounts.restore(account.id, reopened, now)) throw AccountException(AccountErrorCode.TOKEN_INVALID)
        account.email?.let { core.mailer.send(AccountMail(MailKind.DELETION_CANCELLED, it, account.locale)) }
        core.events.publish(AccountEventType.DELETION_CANCELLED, account.id, ip)
        val auth = AccountAuthRepository(core).toAuth(core.accounts.findById(account.id) ?: account) ?: throw AccountException(AccountErrorCode.TOKEN_INVALID)
        return DeletionCancelled(auth, grant.payload?.removeSuffix(AccountAuthRepository.SECOND_FACTOR_MARK) ?: SignInMethods.PASSWORD, passed)
    }
}

/** [DeletionService.issueTicket] 의 결과 — [ticket] 은 한 번만 보이는 원문(저장소에는 해시만) */
data class DeletionTicket(val ticket: String, val expiresAt: Instant) {
    override fun toString() = "DeletionTicket(ticket=<redacted>, expiresAt=$expiresAt)"
}

/** 탈퇴 취소의 결과 — 로그인할 계정과 취소 토큰을 낳은 로그인 수단 ([method]), 토큰이 2단계를 지난 뒤에 나왔는지 ([secondFactorPassed]) */
data class DeletionCancelled(val auth: dev.sumin.skeleton.auth.account.AuthAccount, val method: String, val secondFactorPassed: Boolean = false)

/**
 * 삭제 유예가 끝난 계정을 정리한다 (`deletion.mode`: ANONYMIZE = 행을 남기고 개인정보만 지움 · DELETE = 행까지 지움).
 * 계정 id 를 들고 있는 모듈들의 [AccountErasureListener] 를 **모두** 부른 뒤에야 계정을 건드린다 —
 * 하나라도 실패하면 그 계정은 그대로 두고(반쯤 지워진 상태를 만들지 않는다) 다음 주기에 다시 한다. 한 계정의 실패가 같은 묶음의 다른 계정을 막지 않는다.
 */
class AccountPurgeService(
    private val core: AccountCore,
    private val listeners: () -> List<AccountErasureListener>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 이번에 정리한 계정 수. 다른 실행이 임대를 쥐고 있으면(여러 인스턴스 · 겹친 실행) 아무것도 하지 않고 0 */
    fun purgeDue(): Int {
        val owner = core.lease.tryAcquire(MaintenanceLeases.PURGE_RUN, MaintenanceLeases.RUN_TTL) ?: return 0
        try { return purgeDueLocked() } finally { core.lease.release(MaintenanceLeases.PURGE_RUN, owner) }
    }

    private fun purgeDueLocked(): Int {
        val due = core.accounts.dueForPurge(core.time.now(), core.props.deletion.purgeBatch)
        var purged = 0
        for (account in due) {
            try {
                if (purgeOne(account)) purged++
            } catch (e: Exception) {
                log.warn("purging an account failed; it stays for the next run: {}", e.javaClass.simpleName)
            }
        }
        val retention = core.props.cleanup.expiredRetention
        core.blocks.sweep()   // 만료된 재가입 차단
        core.tokens.sweep(retention)   // 지난 한 번 쓰는 토큰 · 코드 줄도 같이 청소
        core.challenges.sweep(retention)
        return purged
    }

    /** 유예가 이미 끝난(DELETED, `purgeAfter` ≤ 지금) 계정 하나를 **지금** 정리한다 — 이메일 없는 계정 버리기([DiscardService])가 쓴다. 정리했으면 true (리스너 실패 · 이미 선점됨 · 대상 아님이면 false) */
    fun purgeNow(accountId: String): Boolean {
        val account = core.accounts.findById(accountId) ?: return false
        return try { purgeOne(account) } catch (e: Exception) { log.warn("purging an account failed: {}", e.javaClass.simpleName); false }
    }

    private fun purgeOne(account: Account): Boolean {
        // 다시 읽어 아직 지울 계정인지 확인하고 (그 사이 되살려졌으면 건너뛴다), 지울 때도 저장소가 조건으로 한 번 더 막는다
        val now = core.time.now()
        val current = core.accounts.findById(account.id)
        if (current == null || current.status != AccountStatus.DELETED || current.purgeAfter?.isAfter(now) != false) return false
        val keep = core.props.deletion.mode == AccountProperties.Deletion.Mode.ANONYMIZE
        val request = ErasureRequest(account.id, AccountTombstone.of(account.id))
        // 리스너를 부르기 **전에** 선점한다 — 유예 경계에서 취소가 이겨서 계정은 ACTIVE 인데 톰스톤 · 받은편지함 삭제가 이미 실행된 상태가 되지 않게 (선점되면 되살리기 · 상태 변경이 거절된다)
        if (!core.accounts.claimErasure(account.id, now)) return false
        if (runListeners(request).failed) return false
        core.closeSensitiveLinks(current)   // 저장소가 토큰을 같이 지우지 못하는 구현(메모리 · 앱 구현)을 위해
        val done = if (keep) core.accounts.erase(account.id, now) else core.accounts.purge(account.id, now)
        if (done) core.events.publish(AccountEventType.ACCOUNT_PURGED, account.id)
        return done
    }

    /** [runListeners] 의 결과 — [succeeded]: 실패 전에 끝난 고리 수 · [failed]: 하나가 실패해 멈췄다 */
    private class ListenerRun(val succeeded: Int, val failed: Boolean)

    /** 고리를 차례로 부른다 — 하나가 실패하면 거기서 멈춘다 (나머지는 부르지 않는다). 고리는 멱등이다 — 다시 부르면 처음부터 다시 돈다 */
    private fun runListeners(request: ErasureRequest): ListenerRun {
        var succeeded = 0
        for (listener in listeners()) {
            try { listener.erase(request); succeeded++ } catch (e: Exception) {
                log.warn("erasure listener '{}' failed for an account; it stays for the next run: {}", listener.name, e.javaClass.simpleName)
                return ListenerRun(succeeded, failed = true)
            }
        }
        return ListenerRun(succeeded, failed = false)
    }

    /**
     * 운영자가 **정지된** 계정을 유예 없이 지운다 — 같은 고리들을 부르고, 이메일 · 로그인 수단의 재가입 차단(해시)을 남기고, 계정을 지운다(`deletion.mode` 대로).
     * 정지가 아니면 [AccountErrorCode.NOT_SUSPENDED], 이미 지웠으면 [AccountErrorCode.ERASED]. 고리가 실패하면 [AccountErrorCode.ERASURE_RETRY](503) — 계정은 정지 그대로이고 다시 부르면 된다 (멱등).
     * 실패한 고리 **앞에서 성공한 고리가 없으면** 선점을 되돌린다(아무것도 지워지지 않았다 — 정지 해제가 그대로 된다). 일부가 성공한 뒤 실패했으면 선점을 **유지**한다:
     * 이미 지워진 것이 있으니 정지를 풀 수 없고([AccountErrorCode.ERASURE_IN_PROGRESS], 409) 같은 지우기 호출을 다시 불러 끝낸다 — 선점은 정지 상태에서 다시 잡히고 고리는 처음부터 다시 돈다.
     */
    fun eraseSuspended(actorId: String, accountId: String, reason: String?, actorPermissions: Set<String>): Boolean {
        core.requireCanManage(accountId, actorPermissions)
        if (actorId == accountId) throw AccountException(AccountErrorCode.SELF_ACTION_FORBIDDEN)
        val account = core.accounts.findById(accountId) ?: throw AccountException(AccountErrorCode.NOT_FOUND)
        if (account.status == AccountStatus.ERASED) throw AccountException(AccountErrorCode.ERASED)
        if (account.status != AccountStatus.SUSPENDED) throw AccountException(AccountErrorCode.NOT_SUSPENDED)
        val identities = core.accounts.identitiesOf(accountId)
        val keep = core.props.deletion.mode == AccountProperties.Deletion.Mode.ANONYMIZE
        // 선점 — 그 사이 다른 운영자가 정지를 풀었다면 이미 정지가 아니다. 선점한 뒤에는 정지 해제가 거절된다
        if (!core.accounts.claimErasure(accountId, core.time.now(), forced = true)) throw AccountException(AccountErrorCode.NOT_SUSPENDED)
        val run = runListeners(ErasureRequest(accountId, AccountTombstone.of(accountId)))
        if (run.failed) {
            if (run.succeeded == 0) core.accounts.releaseErasureClaim(accountId)   // 아무것도 지워지지 않았다 — 선점이 남아 정지 해제를 영영 막지 않게
            throw AccountException(AccountErrorCode.ERASURE_RETRY)
        }
        core.blocks.add(account, identities, reason, actorId)   // 지우기 전에 — 지운 뒤에는 이메일 · 주체를 알 수 없다
        core.closeSensitiveLinks(account)
        val now = core.time.now()
        val done = if (keep) core.accounts.erase(accountId, now, forced = true) else core.accounts.purge(accountId, now, forced = true)
        if (done) {
            core.events.publish(AccountEventType.ACCOUNT_ERASED_BY_ADMIN, accountId, detail = mapOf("by" to actorId))
            core.events.publish(AccountEventType.REGISTRATION_BLOCK_ADDED, accountId, detail = mapOf("by" to actorId))
        }
        return done
    }
}
