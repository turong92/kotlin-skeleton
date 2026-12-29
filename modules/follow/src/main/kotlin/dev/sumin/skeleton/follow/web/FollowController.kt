package dev.sumin.skeleton.follow.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.CursorResponse
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.openapi.ApiEnvelopeType
import dev.sumin.skeleton.common.openapi.ApiResponseEnvelope
import dev.sumin.skeleton.common.openapi.NoContentOperation
import dev.sumin.skeleton.follow.FollowState
import dev.sumin.skeleton.follow.Follows
import jakarta.validation.Valid
import jakarta.validation.constraints.NotNull
import java.time.Instant
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** [alert] 를 빼면 새 팔로우는 켜고 있던 것은 그대로 둔다. 본문이 없어도 된다 */
data class FollowRequest(val alert: Boolean? = null)

data class FollowAlertRequest(@field:NotNull val on: Boolean?)

data class FollowResponse(val following: Boolean, val alert: Boolean, val since: Instant?)

data class FollowedTargetResponse(val targetId: String, val alert: Boolean, val since: Instant)

private fun FollowState.toResponse() = FollowResponse(following, alert, since)

/** 내 팔로우 - 언제나 호출한 사람의 것만 다룬다. 누가 팔로우하는지는 어디에도 내보내지 않는다 */
@RestController
@RequestMapping("/api/v1/follows")
class FollowController(private val follows: Follows) {
    @PutMapping("/{kind}/{id}")
    fun follow(
        authentication: Authentication?,
        @PathVariable kind: String,
        @PathVariable id: String,
        @Valid @RequestBody(required = false) request: FollowRequest?,
    ): DataResponse<FollowResponse> = Response.ok(follows.follow(accountId(authentication), kind, id, request?.alert).toResponse())

    @DeleteMapping("/{kind}/{id}")
    @NoContentOperation
    fun unfollow(authentication: Authentication?, @PathVariable kind: String, @PathVariable id: String): ResponseEntity<Void> {
        follows.unfollow(accountId(authentication), kind, id)
        return Response.noContent()
    }

    @PutMapping("/{kind}/{id}/alert")
    fun alert(
        authentication: Authentication?,
        @PathVariable kind: String,
        @PathVariable id: String,
        @Valid @RequestBody request: FollowAlertRequest,
    ): DataResponse<FollowResponse> = Response.ok(follows.setAlert(accountId(authentication), kind, id, request.on!!).toResponse())

    @GetMapping("/{kind}")
    @ApiResponseEnvelope(type = ApiEnvelopeType.CURSOR, value = FollowedTargetResponse::class)
    fun list(
        authentication: Authentication?,
        @PathVariable kind: String,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "20") size: Int,
    ): CursorResponse<FollowedTargetResponse> {
        val page = follows.list(accountId(authentication), kind, cursor, size)
        return Response.ok(page.items.map { FollowedTargetResponse(it.targetId, it.alert, it.since) }, page.nextCursor)
    }

    private fun accountId(authentication: Authentication?): String {
        if (authentication == null || !authentication.isAuthenticated || authentication is AnonymousAuthenticationToken) {
            throw ApplicationException("Sign in to manage follows", PlatformErrorCode.UNAUTHORIZED)
        }
        return authentication.name
    }
}
