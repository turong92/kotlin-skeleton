package dev.sumin.skeleton.userblock.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.PageQuery
import dev.sumin.skeleton.common.PageResponse
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.openapi.ApiEnvelopeType
import dev.sumin.skeleton.common.openapi.ApiResponseEnvelope
import dev.sumin.skeleton.common.openapi.NoContentOperation
import dev.sumin.skeleton.userblock.UserBlockView
import dev.sumin.skeleton.userblock.UserBlocks
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import org.springdoc.core.annotations.ParameterObject
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 차단할 사람이 쓴 것을 가리킨다 (예: kind `board.post`, id `12`) */
data class BlockRequest(
    @field:NotBlank @field:Size(max = 64) val kind: String,
    @field:NotBlank @field:Size(max = 128) val id: String,
)

/** 계정 id 도 공개 작성자 id 도 싣지 않는다 - 해제는 [id] 로 한다. [displayName] 은 지금 이름(없거나 지워졌으면 null) */
data class BlockResponse(val id: String, val displayName: String?, val tag: String?, val createdAt: Instant)

private fun UserBlockView.toResponse() = BlockResponse(block.id, author?.name, author?.tag, block.createdAt)

/** 내 차단 - 언제나 호출한 사람의 것만 다룬다 */
@RestController
@RequestMapping("\${skeleton.user-block.base-path:/api/v1/blocks}")
class UserBlockController(private val blocks: UserBlocks) {
    @PostMapping
    fun block(authentication: Authentication?, @Valid @RequestBody request: BlockRequest): DataResponse<BlockResponse> =
        Response.ok(blocks.block(accountId(authentication), request.kind, request.id).toResponse())

    @GetMapping
    @ApiResponseEnvelope(type = ApiEnvelopeType.PAGE, value = BlockResponse::class)
    fun list(authentication: Authentication?, @Valid @ParameterObject @ModelAttribute pageQuery: PageQuery): PageResponse<BlockResponse> {
        val me = accountId(authentication)
        return Response.ok(
            blocks.list(me, pageQuery.offset(), pageQuery.size).map { it.toResponse() },
            pageQuery.toPagination(blocks.count(me)),
        )
    }

    @DeleteMapping("/{id}")
    @NoContentOperation
    fun unblock(authentication: Authentication?, @PathVariable id: String): ResponseEntity<Void> {
        blocks.unblock(accountId(authentication), id)
        return Response.noContent()
    }

    private fun accountId(authentication: Authentication?): String {
        if (authentication == null || !authentication.isAuthenticated || authentication is AnonymousAuthenticationToken) {
            throw ApplicationException("Sign in to manage blocks", PlatformErrorCode.UNAUTHORIZED)
        }
        return authentication.name
    }
}
