package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.abuse.RateLimitedException
import dev.sumin.skeleton.account.challenge.ChallengePurposes
import dev.sumin.skeleton.account.challenge.CodeCheck
import dev.sumin.skeleton.account.mail.AccountMail
import dev.sumin.skeleton.account.mail.MailKind
import dev.sumin.skeleton.common.FieldValidationException

/**
 * 이메일이 없는 계정의 다시 인증 — **지금 새로 받은** 증거 하나: 인가 코드, 또는 앱 SDK 의 [idToken] · [accessToken] (+[nonce]). 셋 중 정확히 하나여야 하고(아니면 400),
 * 이미 이 계정에 연결된 제공자의 것이어야 한다
 */
data class SocialReauth(
    val provider: String, val authorizationCode: String? = null, val redirectUri: String? = null, val codeVerifier: String? = null, val nonce: String? = null, val state: String? = null,
    val idToken: String? = null, val accessToken: String? = null,
) {
    init { requireOneSocialProof(authorizationCode, idToken, accessToken) }

    override fun toString() = "SocialReauth(provider=$provider, <credentials redacted>)"
}

/** 소셜 증거 필드는 인가 코드 · ID 토큰 · 액세스 토큰 중 **정확히 하나** — 없거나 둘 이상이면 `400 COMMON.VALIDATION_FAILED` */
fun requireOneSocialProof(authorizationCode: String?, idToken: String?, accessToken: String?) {
    val sent = listOf("authorizationCode" to authorizationCode, "idToken" to idToken, "accessToken" to accessToken).filter { !it.second.isNullOrBlank() }.map { it.first }
    if (sent.isEmpty()) throw FieldValidationException("authorizationCode", "Required", "send exactly one of authorizationCode, idToken, accessToken")
    if (sent.size > 1) throw FieldValidationException(sent[1], "NotAllowed", "send exactly one of authorizationCode, idToken, accessToken")
}

/** 소셜 다시 인증을 확인하는 고리 — `auth-social` 이 있을 때 [dev.sumin.skeleton.account.social.AccountSocialAutoConfiguration] 이 내놓는다 */
fun interface SocialReauthVerifier {
    /** 코드가 [accountId] 에 이미 연결된 제공자 계정의 것이면 true (코드 교환 실패 · 다른 계정의 것이면 false) */
    fun verify(accountId: String, proof: SocialReauth): Boolean
}

/**
 * 다시 인증에 쓰는 증거 — 계정이 가진 것에 맞는 하나만 의미가 있다 (비밀번호 · 메일 코드 · 이메일 없는 계정의 소셜 코드).
 * [deletionTicket] 은 삭제만 본다([DeletionService.issueTicket] 이 소셜 증명을 먼저 확인하고 낸 1회용 표) — 다른 재인증은 무시한다.
 */
data class ReauthInput(val currentPassword: String? = null, val confirmationCode: String? = null, val social: SocialReauth? = null, val deletionTicket: String? = null) {
    override fun toString() = "ReauthInput(<redacted>)"
}

/**
 * 민감한 일(이메일 변경 · 첫 비밀번호 · 로그인 수단 연결 · 해제 · 삭제) 앞의 **다시 인증** — 15분짜리 액세스 토큰 하나가 영구 자격(바뀐 주소 · 새 비밀번호 · 붙은 소셜)으로 바뀌지 못하게 한다:
 *  - 비밀번호가 있는 계정: 현재 비밀번호
 *  - 비밀번호는 없고 주소가 있는 계정: 그 주소로 보낸 6자리 코드 ([requestConfirmation]) — 계정 · **세션**에 묶여 있어 다른 세션에서는 못 쓴다
 *  - 주소가 없는 계정(Naver · 확인 안 된 이메일로 가입한 소셜): **지금 새로 받은** 이미 연결된 제공자의 인가 코드 ([SocialReauth])
 */
class Reauth(private val core: AccountCore) {
    /** [check] 가 통과한 뒤 일이 끝까지 가면 [commit] — 정책 검사 같은 실패가 코드를 태우지 않게 둘로 나눈다 */
    class Proof internal constructor(private val onCommit: () -> Unit) {
        fun commit() = onCommit()

        companion object { val NONE = Proof {} }
    }

    /** 계정 주소로 6자리 코드를 보낸다 — 이 세션에서만 쓸 수 있다 (응답은 늘 같다 — 주소가 없으면 조용히, [CodeWindow] 도 같은 계산) */
    fun requestConfirmation(accountId: String, sessionId: String?): CodeWindow {
        val account = core.accounts.findById(accountId) ?: throw AccountException(AccountErrorCode.NOT_FOUND)
        val c = core.props.emailChange
        val a = core.limits.acquire("reauth-confirmation:account", accountId, c.perAccount, c.perAccountWindow)
        if (!a.allowed) throw RateLimitedException(a.retryAfterSeconds)
        val window = core.codeWindow(c.ttl)
        val email = account.email ?: return window
        val opened = core.challenges.open(ChallengePurposes.REAUTH, accountId, c.ttl, core.props.verification.maxAttempts, accountId = accountId, sessionId = sessionId)
        core.tasks.run("reauth-confirmation") {
            core.mailer.send(AccountMail(MailKind.REAUTH_CODE, email, account.locale, vars = mapOf("code" to opened.code, "minutes" to c.ttl.toMinutes().toString())))
        }
        return window
    }

    /**
     * 통과하면 [Proof] — 일을 마친 뒤 `commit()`. 코드는 틀리면 [CodeInvalidException](남은 시도), 없음 · 만료 · 소진 · 다른 세션이면 CODE_EXPIRED, 아예 안 보냈으면 REAUTH_REQUIRED.
     * [codePurpose]: 메일 코드의 용도 (삭제는 따로). [passwordFailure]: 비밀번호가 틀렸을 때의 에러.
     * [socialInsteadOfCode]: 비밀번호 없이 주소가 있는 계정이 소셜 코드를 보내면 메일 코드 대신 그것으로 증명한다 — 삭제만 켠다(주소 · 수단을 바꾸는 일은 여전히 메일 코드).
     */
    fun check(
        account: Account, input: ReauthInput, sessionId: String?,
        codePurpose: String = ChallengePurposes.REAUTH, passwordFailure: AccountErrorCode = AccountErrorCode.CURRENT_PASSWORD_INVALID,
        socialInsteadOfCode: Boolean = false,
    ): Proof {
        val email = account.email
        // 비밀번호 포트(`account-password`)가 없으면 비밀번호 줄은 없다 — 메일 코드 · 소셜 길로 간다
        val credentials = core.passwords()
        val hash = if (credentials == null) null else email?.let { core.accounts.findIdentity(SignInMethods.PASSWORD, it)?.secret }
        if (hash != null) {
            if (input.currentPassword == null || !credentials!!.matches(input.currentPassword, hash)) throw AccountException(passwordFailure)
            return Proof.NONE
        }
        if (email == null || (socialInsteadOfCode && input.social != null)) return socialProof(account, input.social)
        val code = input.confirmationCode ?: throw AccountException(AccountErrorCode.REAUTH_REQUIRED)
        val row = when (val checked = core.challenges.checkOpen(codePurpose, account.id, code, sessionId)) {
            is CodeCheck.Ok -> checked.row
            is CodeCheck.Wrong -> throw if (checked.attemptsLeft <= 0) AccountException(AccountErrorCode.CODE_EXPIRED) else CodeInvalidException(checked.attemptsLeft)
            CodeCheck.Gone -> throw AccountException(AccountErrorCode.CODE_EXPIRED)
        }
        // 코드는 한 번만 — 일을 끝까지 하고 나서 태운다 (두 요청이 한 코드로 겹치면 하나만 이긴다)
        return Proof { if (!core.challenges.consume(row.id)) throw AccountException(AccountErrorCode.CODE_EXPIRED) }
    }

    /** 계정 id 만 가진 다른 모듈(`auth-mfa` · `api-key` …)용 — 계정을 읽어 위와 똑같이 확인한다. 없는 계정이면 `ACCOUNT.NOT_FOUND` */
    fun check(
        accountId: String, input: ReauthInput, sessionId: String?,
        codePurpose: String = ChallengePurposes.REAUTH, passwordFailure: AccountErrorCode = AccountErrorCode.CURRENT_PASSWORD_INVALID,
    ): Proof = check(core.accounts.findById(accountId) ?: throw AccountException(AccountErrorCode.NOT_FOUND), input, sessionId, codePurpose, passwordFailure)

    /** 이메일이 없는 계정 — 이미 연결된 제공자의 **새** 인가 코드. 확인할 고리가 없거나(소셜 모듈 없음) 안 보냈으면 REAUTH_REQUIRED, 이 계정의 것이 아니면 REAUTH_FAILED */
    private fun socialProof(account: Account, social: SocialReauth?): Proof {
        social ?: throw AccountException(AccountErrorCode.REAUTH_REQUIRED)
        val verifier = core.socialReauth() ?: throw AccountException(AccountErrorCode.REAUTH_REQUIRED)
        val login = core.props.login
        val a = core.limits.acquire("reauth-social:account", account.id, login.perAccount, login.window)
        if (!a.allowed) throw RateLimitedException(a.retryAfterSeconds)
        if (!verifier.verify(account.id, social)) throw AccountException(AccountErrorCode.REAUTH_FAILED)
        return Proof.NONE
    }
}
