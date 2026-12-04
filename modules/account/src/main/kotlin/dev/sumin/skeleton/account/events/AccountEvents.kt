package dev.sumin.skeleton.account.events

import java.time.Instant
import org.slf4j.LoggerFactory

enum class AccountEventType {
    SIGN_UP, EMAIL_VERIFIED, LOGIN_SUCCESS, LOGIN_FAILURE, LOGIN_THROTTLED, MAGIC_LINK_REQUESTED,
    PASSWORD_RESET_REQUESTED, PASSWORD_RESET, PASSWORD_CHANGED, EMAIL_CHANGE_REQUESTED, EMAIL_CHANGED, CONTACT_EMAIL_CHANGED,
    SESSION_REVOKED, SESSIONS_REVOKED, REFRESH_REUSE_DETECTED,
    IDENTITY_LINKED, IDENTITY_UNLINKED, ACCOUNT_SUSPENDED, ACCOUNT_UNSUSPENDED, ROLE_GRANTED, ROLE_REVOKED,
    DELETION_SCHEDULED, ACCOUNT_RESTORED, ACCOUNT_PURGED, ADMIN_BOOTSTRAPPED,
    /** 이메일 없는 계정(주소를 가진 적 없음, `email.required`)을 본인이 즉시 버렸다 — `via` = fresh_login | reauth | retry */
    ACCOUNT_DISCARDED,
    /** 운영자가 이메일 · 비밀번호 계정을 만들었다 — detail `by`(운영자 계정). 비밀번호 · 주소는 싣지 않는다 */
    ACCOUNT_CREATED_BY_ADMIN,
    ACCOUNT_ERASED_BY_ADMIN, REGISTRATION_BLOCK_ADDED, REGISTRATION_BLOCK_REMOVED, REGISTRATION_BLOCKED, DELETION_CANCELLED,
    /** 관리자가 `author-profile` 의 연결 조회를 했다 — 대상 계정 + `by`(관리자). detail 에 프로필 id 를 싣지 않는다 */
    AUTHOR_LINK_VIEWED,
    /** 로그인 아이디를 정했다 — 값은 detail 에 싣지 않는다 (`via` = sign_up | gate) */
    LOGIN_ID_SET,
    /** 아이디 찾기 메일을 보냈다 — 계정이 있을 때만 (없으면 이벤트도 없다) */
    LOGIN_ID_REMINDER_SENT,
    /** API 키를 만들었다 — detail `keyId` · `by`(만든 계정). 토큰은 싣지 않는다 */
    API_KEY_CREATED,
    /** API 키를 회수했다(본인 또는 운영자) — detail `keyId` · `by`(회수한 계정). 사유 · 토큰은 싣지 않는다 */
    API_KEY_REVOKED,
    /** 2단계 인증(TOTP)을 켰다(재등록 포함) — detail `via` = enrollment | re_enrollment. 비밀 · 코드는 싣지 않는다. 이 아래 `MFA_*` 도 같다 */
    MFA_ENABLED,
    /** 본인이 2단계 인증을 껐다 */
    MFA_DISABLED,
    /** 운영자가 대상의 2단계 인증을 풀었다 — detail `by`(운영자 계정). 사유는 운영 기록에만 */
    MFA_RESET_BY_ADMIN,
    /** 복구 코드를 새로 받았다(옛 코드는 모두 무효) */
    MFA_RECOVERY_CODES_REGENERATED,
    /** 복구 코드로 로그인 · 끄기를 했다 — detail `remaining`(남은 개수) */
    MFA_RECOVERY_CODE_USED,
    /** 두 번째 단계를 통과했다 — detail `method` = totp | recovery_code */
    MFA_VERIFIED,
    /** 비밀번호는 맞았지만 두 번째 단계 코드가 틀렸다 */
    MFA_FAILED,
    /** 두 번째 단계 틀린 시도가 계정 한도에 걸렸다(창마다 한 번) */
    MFA_THROTTLED,
}

/**
 * 계정에 일어난 일 하나. [detail] 에는 **토큰 · 비밀번호 · 이메일 원문을 싣지 않는다** (방법 · 이유 같은 짧은 코드, 계정이 없는 실패는 입력 해시 앞자리).
 * [accountId] 가 없을 수 있다 (없는 계정에 대한 로그인 실패).
 */
data class AccountEvent(
    val type: AccountEventType,
    val accountId: String?,
    val at: Instant,
    val ip: String? = null,
    val detail: Map<String, String> = emptyMap(),
)

/** 계정 이벤트를 듣는다 — 빈으로 등록하면 모든 이벤트를 받는다 (감사 표 · 경보 · 지표). 던지는 듣는 쪽은 로그만 남기고 다른 듣는 쪽에 영향이 없다 */
fun interface AccountEventListener {
    fun on(event: AccountEvent)
}

/** 계정 모듈이 모든 인증 사건을 내보내는 한 곳 */
interface AccountEventPublisher {
    fun publish(type: AccountEventType, accountId: String? = null, ip: String? = null, detail: Map<String, String> = emptyMap())

    companion object {
        val NONE: AccountEventPublisher = object : AccountEventPublisher {
            override fun publish(type: AccountEventType, accountId: String?, ip: String?, detail: Map<String, String>) = Unit
        }
    }
}

class DefaultAccountEventPublisher(
    private val now: () -> Instant,
    private val listeners: () -> List<AccountEventListener>,
) : AccountEventPublisher {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun publish(type: AccountEventType, accountId: String?, ip: String?, detail: Map<String, String>) {
        val event = AccountEvent(type, accountId, now(), ip, detail)
        listeners().forEach {
            try { it.on(event) } catch (e: Exception) { log.warn("account event listener failed type={}: {}", type, e.javaClass.simpleName) }
        }
    }
}

/** 기본 듣는 쪽 — 한 줄 로그 (계정 id 와 유형만. 이메일 · 토큰 없음) */
class LoggingAccountEventListener : AccountEventListener {
    private val log = LoggerFactory.getLogger("dev.sumin.skeleton.account.events")

    override fun on(event: AccountEvent) {
        log.info("account event type={} account={} ip={} detail={}", event.type, event.accountId ?: "-", event.ip ?: "-", event.detail)
    }
}

/**
 * `auth-session` 의 [SessionEvent] 를 계정 이벤트로 잇는다 — 재사용 탐지가 감사 표 · 주인 경보 · 로그에 닿는 길이다.
 * 세션 모듈이 없으면 이 빈은 아무도 부르지 않는다.
 */
class AccountSessionEventListener(private val events: AccountEventPublisher, private val onUserRevokedAll: (String) -> Unit = {}) : dev.sumin.skeleton.auth.session.SessionEventListener {
    override fun on(event: dev.sumin.skeleton.auth.session.SessionEvent) {
        val detail = buildMap {
            event.sessionId?.let { put("session", it) }
            if (event.count > 0) put("count", event.count.toString())
            event.reason?.let { put("reason", it) }
            event.userAgent?.let { put("ua", it) }
            event.reusedAfterSeconds?.let { put("reused_after_s", it.toString()) }
        }
        val type = when (event.type) {
            dev.sumin.skeleton.auth.session.SessionEventType.REFRESH_REUSE_DETECTED -> AccountEventType.REFRESH_REUSE_DETECTED
            dev.sumin.skeleton.auth.session.SessionEventType.SESSION_REVOKED -> AccountEventType.SESSION_REVOKED
            dev.sumin.skeleton.auth.session.SessionEventType.SESSIONS_REVOKED -> AccountEventType.SESSIONS_REVOKED
        }
        events.publish(type, event.accountId, event.ip, detail)
        // 사용자가 직접 "모든 기기에서 로그아웃" — 주인의 복구 동작이다 (계정 모듈 안에서 세션을 닫는 일은 이 이유를 쓰지 않는다)
        if (event.type == dev.sumin.skeleton.auth.session.SessionEventType.SESSIONS_REVOKED && event.reason == dev.sumin.skeleton.auth.session.SessionRevokeReasons.USER_REVOKED_ALL) onUserRevokedAll(event.accountId)
    }
}
