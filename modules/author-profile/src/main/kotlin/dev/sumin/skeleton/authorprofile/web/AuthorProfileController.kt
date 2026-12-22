package dev.sumin.skeleton.authorprofile.web

import dev.sumin.skeleton.account.DisplayNameRules
import dev.sumin.skeleton.account.AccountAvatars
import dev.sumin.skeleton.account.SignedAvatar
import dev.sumin.skeleton.authorprofile.AuthorProfileErrorCode
import dev.sumin.skeleton.authorprofile.AuthorProfileException
import dev.sumin.skeleton.authorprofile.AuthorProfileProperties
import dev.sumin.skeleton.authorprofile.AuthorProfileService
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.ListResponse
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.WithoutReadOnlyGet
import dev.sumin.skeleton.common.openapi.ApiEnvelopeType
import dev.sumin.skeleton.common.openapi.ApiResponseEnvelope
import dev.sumin.skeleton.common.openapi.CreatedOperation
import dev.sumin.skeleton.common.openapi.NoContentOperation
import dev.sumin.skeleton.idempotency.IdempotentOperation
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder

/**
 * 내 작성자 프로필 HTTP — 변환만 한다. [AuthorProfileWebAutoConfiguration] 이 등록한다 (`skeleton.author-profile.http.enabled=false` 로 끈다).
 * 경로는 `skeleton.author-profile.http.base-path`(기본 `/api/v1/author-profiles`). 로그인이 필요하고 호출자는 `Authentication.name` 이다.
 * 만들기(`POST`)에는 `@IdempotentOperation` 을 단다 — 앱이 `idempotency` 모듈을 끼우면 `Idempotency-Key` 가 **필수**가 되고 같은 키는 첫 응답을 재생한다
 * (프론트가 네트워크 오류를 같은 키로 재시도하는 계약). 모듈이 없으면 이 애너테이션은 JVM 이 건너뛴다 (`compileOnly`, `src/noOptionalTest` 가 증명한다).
 */
@RestController
@RequestMapping("\${skeleton.author-profile.http.base-path:/api/v1/author-profiles}")
@Tag(name = "Author profile")
class AuthorProfileController(
    private val service: AuthorProfileService,
    private val callers: AuthorProfileCallers,
    private val properties: AuthorProfileProperties,
    private val avatars: AccountAvatars = AccountAvatars.NONE,
) {
    @Operation(summary = "Profile limits", description = "maxPerAccount (living profiles per account, first profile included) and nameMaxLength.")
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AuthorProfileConfigResponse::class)
    @GetMapping("/config")
    fun config(authentication: Authentication?): DataResponse<AuthorProfileConfigResponse> {
        callers.accountId(authentication)
        return Response.ok(AuthorProfileConfigResponse(properties.maxPerAccount, DisplayNameRules.MAX))
    }

    @Operation(
        summary = "My living profiles, oldest first",
        description = "Guarantees the first profile first (and adopts the account's old posts into it). name is null for a nameless first profile; tag is null when the display-name mode has no visible tag.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.LIST, value = AuthorProfileResponse::class)
    @WithoutReadOnlyGet // 첫 프로필을 만들 수 있다
    @GetMapping
    fun list(authentication: Authentication?): ListResponse<AuthorProfileResponse> {
        val accountId = callers.accountId(authentication)
        service.ensureFirstProfile(accountId)
        return Response.ok(service.list(accountId).map { it.toResponse(avatars) { p -> service.avatarCurrent(p.id, p.avatarKey) } })
    }

    @Operation(
        summary = "Create a profile",
        description = "400 with errors[].field=name (Required, Size, Pattern, Reserved); 409 AUTHOR_PROFILE.NAME_TAKEN or AUTHOR_PROFILE.LIMIT_REACHED; 429 AUTHOR_PROFILE.RATE_LIMITED (Retry-After).",
    )
    @CreatedOperation
    @IdempotentOperation
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AuthorProfileResponse::class)
    @PostMapping
    fun create(authentication: Authentication?, @RequestBody request: AuthorProfileNameRequest): ResponseEntity<DataResponse<AuthorProfileResponse>> {
        val profile = service.create(callers.accountId(authentication), request.name).toResponse(avatars) { p -> service.avatarCurrent(p.id, p.avatarKey) }
        return Response.created(ServletUriComponentsBuilder.fromCurrentRequest().path("/{id}").buildAndExpand(profile.id).toUri(), profile)
    }

    @Operation(
        summary = "Rename a profile (past posts show the new name) and/or set its picture",
        description = "Same errors as create. name may be left out when avatarKey is sent. avatarKey: a string sets, null clears, a missing field keeps the picture; 400 COMMON.VALIDATION_FAILED for a key that is not the caller's upload, contains the account id, is used elsewhere (the account's or another profile's picture) or when the app has no storage. A refused request changes nothing. A profile that is someone else's, missing or deleted is the same 404 AUTHOR_PROFILE.NOT_FOUND.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AuthorProfileResponse::class)
    @PatchMapping("/{id}")
    fun rename(authentication: Authentication?, @PathVariable id: String, @RequestBody request: AuthorProfileNameRequest): DataResponse<AuthorProfileResponse> =
        Response.ok(service.update(callers.accountId(authentication), id, request.name, request.avatarKey).toResponse(avatars) { p -> service.avatarCurrent(p.id, p.avatarKey) })

    @Operation(summary = "Short-lived signed address of this profile's own picture", description = "404 AUTHOR_PROFILE.NOT_FOUND for a profile that is not the caller's, missing or deleted. The same 404 when there is no picture or signed reads are off.")
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = SignedAvatar::class)
    @WithoutReadOnlyGet // 프로필 이미지의 줄이 없으면 만든다
    @GetMapping("/{id}/avatar")
    fun avatar(authentication: Authentication?, @PathVariable id: String): DataResponse<SignedAvatar> =
        Response.ok(service.avatarSigned(callers.accountId(authentication), id) ?: throw AuthorProfileException(AuthorProfileErrorCode.NOT_FOUND))

    @Operation(
        summary = "Delete a profile (immediately, for good; its posts stay as a deleted user)",
        description = "A profile that is someone else's, missing or deleted is the same 404 AUTHOR_PROFILE.NOT_FOUND.",
    )
    @NoContentOperation
    @DeleteMapping("/{id}")
    fun delete(authentication: Authentication?, @PathVariable id: String): ResponseEntity<Void> {
        service.delete(callers.accountId(authentication), id)
        return Response.noContent()
    }
}
