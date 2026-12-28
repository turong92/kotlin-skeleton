package dev.sumin.skeleton.account.web

import dev.sumin.skeleton.account.DeletionService
import dev.sumin.skeleton.account.EmailChangeService
import dev.sumin.skeleton.account.MeView
import dev.sumin.skeleton.account.ProfileChange
import dev.sumin.skeleton.account.ProfileService
import dev.sumin.skeleton.account.Reauth
import dev.sumin.skeleton.account.SignedAvatar
import dev.sumin.skeleton.account.signin.IdentityService
import dev.sumin.skeleton.account.signin.IdentityView
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.ListResponse
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.WithoutReadOnlyGet
import dev.sumin.skeleton.common.openapi.AcceptedOperation
import dev.sumin.skeleton.common.web.ClientIps
import dev.sumin.skeleton.idempotency.IdempotentOperation
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 로그인한 사람의 계정: 프로필 · 이메일 변경 · 로그인 수단 · 삭제. HTTP 변환만. [AccountWebAutoConfiguration] 이 등록한다. */
@RestController
@RequestMapping("/api/v1/account")
@Tag(name = "Account")
class AccountController(
    private val callers: AccountCallers,
    private val profile: ProfileService,
    private val emailChange: EmailChangeService,
    private val identities: IdentityService,
    private val deletion: DeletionService,
    private val reauth: Reauth,
    private val discard: dev.sumin.skeleton.account.DiscardService,
    private val clientIps: ClientIps = ClientIps(),
) {
    @Operation(summary = "My profile, roles and sign-in methods")
    @WithoutReadOnlyGet // 프로필 이미지의 줄이 없으면 만든다
    @GetMapping("/me")
    fun me(authentication: Authentication?): DataResponse<MeView> = Response.ok(profile.me(callers.require(authentication).accountId))

    @Operation(
        summary = "Update display name, locale, time zone or profile picture",
        description = "400 with errors[].field=displayName for a name the rules refuse (Size, Pattern, Reserved); 409 ACCOUNT.DISPLAY_NAME_TAKEN when the display-name mode forbids the clash. avatarKey: a string sets, null clears, a missing field keeps the picture; a key that is not the caller's upload, or any avatarKey in an app without storage, is 400 COMMON.VALIDATION_FAILED. A refused update changes nothing.",
    )
    @PatchMapping("/me")
    fun update(authentication: Authentication?, @Valid @RequestBody request: UpdateProfileRequest): DataResponse<MeView> =
        Response.ok(profile.update(callers.require(authentication).accountId, ProfileChange(request.displayName, request.locale, request.timeZone, request.avatarKey)))

    @Operation(
        summary = "Short-lived signed address of my own profile picture",
        description = "404 when there is no picture or signed reads are off (same answer; the display variant when the image module is on, 404 while it is still converting).",
    )
    @WithoutReadOnlyGet // 프로필 이미지의 줄이 없으면 만든다
    @GetMapping("/me/avatar")
    fun avatar(authentication: Authentication?): DataResponse<SignedAvatar> =
        Response.ok(profile.avatarSigned(callers.require(authentication).accountId) ?: throw dev.sumin.skeleton.account.AccountException(dev.sumin.skeleton.account.AccountErrorCode.NOT_FOUND))

    @Operation(
        summary = "Ask to change the account email; a 6-digit code goes to the NEW address and nothing changes until it is entered in this session (202)",
        description = "Re-authenticate with currentPassword, or confirmationCode (account without a password), or socialReauth (account without an address).",
    )
    @IdempotentOperation(ignoredBodyFields = ["currentPassword", "confirmationCode", "socialReauth"], cacheClientErrors = false)
    @PostMapping("/email/change")
    @AcceptedOperation
    fun changeEmail(authentication: Authentication?, @Valid @RequestBody request: ChangeEmailRequest): ResponseEntity<DataResponse<CodeIssuedResponse>> {
        val caller = callers.require(authentication)
        val window = emailChange.request(caller.accountId, request.newEmail!!, reauthOf(request.currentPassword, request.confirmationCode, request.socialReauth), caller.sessionId)
        return Response.accepted(CodeIssuedResponse.of("VERIFICATION_SENT", window))
    }

    @Operation(
        summary = "Enter the code mailed to the new address (only in the session that asked); the email switches and the OTHER sessions are signed out",
        description = "400 ACCOUNT.CODE_INVALID (data.attemptsLeft), 410 ACCOUNT.CODE_EXPIRED, 409 ACCOUNT.EMAIL_TAKEN.",
    )
    @PostMapping("/email/change/confirm")
    fun confirmEmailChange(authentication: Authentication?, @Valid @RequestBody request: CodeRequest, http: HttpServletRequest): ResponseEntity<Void> {
        val caller = callers.require(authentication)
        val client = clientIps.of(http)
        emailChange.confirm(caller.accountId, caller.sessionId, request.code!!, client.ip, client.limitKey)
        return Response.noContent()
    }

    @Operation(summary = "Mail a 6-digit code that re-authenticates an account that has no password (for email change, first password, social link, unlink); only this session can use it")
    @PostMapping("/reauth/confirmation")
    @AcceptedOperation
    fun reauthConfirmation(authentication: Authentication?): ResponseEntity<DataResponse<CodeIssuedResponse>> {
        val caller = callers.require(authentication)
        return Response.accepted(CodeIssuedResponse.of("ACCEPTED", reauth.requestConfirmation(caller.accountId, caller.sessionId)))
    }

    @Operation(summary = "Sign-in methods linked to this account")
    @GetMapping("/identities")
    fun identities(authentication: Authentication?): ListResponse<IdentityView> = Response.ok(identities.list(callers.require(authentication).accountId))

    @Operation(
        summary = "Unlink a sign-in method (re-authentication required; 409 ACCOUNT.LAST_SIGN_IN_METHOD for the last one)",
        description = "Optional JSON body { currentPassword?, confirmationCode?, socialReauth? } — the proof that fits the account.",
    )
    @DeleteMapping("/identities/{id}")
    fun unlink(authentication: Authentication?, @PathVariable id: String, @Valid @RequestBody(required = false) request: ReauthRequest?): ResponseEntity<Void> {
        val caller = callers.require(authentication)
        identities.unlink(caller.accountId, id, caller.sessionId, reauthOf(request?.currentPassword, request?.confirmationCode, request?.socialReauth))
        return Response.noContent()
    }

    @Operation(summary = "Mail a 6-digit code for deleting an account that has no password; only this session can use it")
    @PostMapping("/delete/confirmation")
    @AcceptedOperation
    fun deletionConfirmation(authentication: Authentication?): ResponseEntity<DataResponse<CodeIssuedResponse>> {
        val caller = callers.require(authentication)
        return Response.accepted(CodeIssuedResponse.of("ACCEPTED", deletion.requestConfirmation(caller.accountId, caller.sessionId)))
    }

    @Operation(
        summary = "Check a fresh social code for deleting the account WITHOUT deleting anything; returns a 5 minute single-use deletion ticket bound to this account and session",
        description = "Only when skeleton.account.deletion.social-reauth=true; otherwise 404 COMMON.NOT_FOUND. " +
            "Body { socialReauth }. 200 { deletionTicket, expiresAt }; send the ticket as POST /account/delete { deletionTicket } after the app has done its own cleanup. " +
            "400 ACCOUNT.REAUTH_FAILED (code of another account / already used / an account with a password), 403 ACCOUNT.SUSPENDED_CANNOT_DELETE, 409 ACCOUNT.DELETION_BLOCKED / ACCOUNT.LAST_ADMIN, 429 when rate limited. Nothing changes when it fails.",
    )
    @PostMapping("/delete/reauth")
    fun deletionReauth(authentication: Authentication?, @Valid @RequestBody request: DeletionReauthRequest): DataResponse<DeletionTicketResponse> {
        val caller = callers.require(authentication)
        val issued = deletion.issueTicket(caller.accountId, request.socialReauth!!.toReauth(), caller.sessionId)
        return Response.ok(DeletionTicketResponse(issued.ticket, issued.expiresAt))
    }

    @Operation(
        summary = "Delete the account (re-authenticate with the password, the mailed code, a fresh social code of a linked provider, or a deletion ticket from /delete/reauth)",
        description = "Sign-in is blocked at once; the data is erased after skeleton.account.deletion.grace. A deletionTicket is checked before any other proof. " +
            "A social code stands in for the mailed code of an account with an address only when skeleton.account.deletion.social-reauth=true.",
    )
    @IdempotentOperation(ignoredBodyFields = ["currentPassword", "confirmationCode", "socialReauth", "deletionTicket"], cacheClientErrors = false)
    @PostMapping("/delete")
    @AcceptedOperation
    fun delete(authentication: Authentication?, @Valid @RequestBody request: DeleteAccountRequest): ResponseEntity<DataResponse<DeletionResponse>> {
        val caller = callers.require(authentication)
        val input = reauthOf(request.currentPassword, request.confirmationCode, request.socialReauth).copy(deletionTicket = request.deletionTicket)
        val purgeAfter = deletion.delete(caller.accountId, input, caller.sessionId)
        return Response.accepted(DeletionResponse("DELETION_SCHEDULED", purgeAfter))
    }

    @Operation(
        summary = "Discard an account without an email at once (email.required=true in either mode, no address ever, active): no grace period, the sign-in methods are freed",
        description = "Meaning: an account that could not write anything is erased without the grace period. For the shell account a returning user got by signing in with a social account while having an email account: discard it, sign in to the real account and link the social method there. " +
            "An account that already chose a login ID can be discarded too; the ID is erased with it and can never be used again. Same conditions and same re-authentication in both email.required-when modes. " +
            "204 on success (all sessions are closed). 409 ACCOUNT.DISCARD_NOT_ALLOWED when the account has an address, the setting is off or the account is not active (a suspended account cannot be discarded); " +
            "403 ACCOUNT.REAUTH_REQUIRED / 400 ACCOUNT.REAUTH_FAILED for a session that did not just log in (send socialReauth with a fresh provider code); 409 ACCOUNT.LAST_ADMIN; " +
            "503 ACCOUNT.ERASURE_RETRY when another module's erasure failed - repeat the call.",
    )
    @IdempotentOperation(ignoredBodyFields = ["socialReauth"], cacheClientErrors = false)
    @PostMapping("/discard")
    fun discard(authentication: Authentication?, @Valid @RequestBody(required = false) request: DiscardAccountRequest?): ResponseEntity<Void> {
        val caller = callers.require(authentication)
        discard.discard(caller.accountId, reauthOf(null, null, request?.socialReauth), caller.sessionId)
        return Response.noContent()
    }
}
