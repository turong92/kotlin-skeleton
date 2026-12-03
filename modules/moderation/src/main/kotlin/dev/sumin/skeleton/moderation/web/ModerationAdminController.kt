package dev.sumin.skeleton.moderation.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.CursorResponse
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.moderation.HiddenBy
import dev.sumin.skeleton.moderation.Moderation
import dev.sumin.skeleton.moderation.ModerationPermissions
import dev.sumin.skeleton.moderation.ModerationStatus
import dev.sumin.skeleton.moderation.ModerationTarget
import dev.sumin.skeleton.moderation.QueueItem
import java.time.Instant
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class QueueItemResponse(
    val targetKind: String,
    val targetId: String,
    val openReports: Long,
    val latestReportAt: Instant,
    val reasons: Map<String, Long>,
    val latestSnapshot: String?,
    val status: ModerationStatus,
    val hiddenBy: HiddenBy?,
    val restorable: Boolean,
)

data class TargetResponse(
    val kind: String,
    val id: String,
    val status: ModerationStatus,
    val hiddenBy: HiddenBy?,
    val restorable: Boolean,
    val updatedAt: Instant,
    val updatedBy: String?,
)

private fun QueueItem.toResponse() = QueueItemResponse(targetKind, targetId, openReports, latestReportAt, reasons, latestSnapshot, status, hiddenBy, restorable)

private fun ModerationTarget.toResponse() = TargetResponse(kind, id, status, hiddenBy, restorable, updatedAt, updatedBy)

/**
 * 운영자 경로(`skeleton.moderation.admin.enabled=true` 일 때만 - 꺼져 있으면 경로가 없어 404). 보기(`moderation.read`)와 처리(`moderation.manage`)를
 * 매 호출 판정한다 - 익명 401 · 권한 없음 403.
 */
@RestController
@RequestMapping("\${skeleton.moderation.admin.base-path:/api/v1/admin/moderation}")
class ModerationAdminController(
    private val moderation: Moderation,
    private val access: OperatorAccess,
) {
    @GetMapping("/queue")
    fun queue(
        authentication: Authentication?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
    ): CursorResponse<QueueItemResponse> {
        operator(authentication, ModerationPermissions.READ)
        val page = moderation.queue(kind, cursor, limit)
        return Response.ok(page.items.map { it.toResponse() }, page.nextCursor)
    }

    @GetMapping("/targets")
    fun targets(
        authentication: Authentication?,
        @RequestParam(required = false) status: ModerationStatus?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
    ): CursorResponse<TargetResponse> {
        operator(authentication, ModerationPermissions.READ)
        val page = moderation.targets(status, kind, cursor, limit)
        return Response.ok(page.items.map { it.toResponse() }, page.nextCursor)
    }

    @PostMapping("/targets/{kind}/{id}/uphold")
    fun uphold(authentication: Authentication?, @PathVariable kind: String, @PathVariable id: String): DataResponse<TargetResponse> =
        Response.ok(moderation.uphold(operator(authentication, ModerationPermissions.MANAGE).accountId, kind, id).toResponse())

    @PostMapping("/targets/{kind}/{id}/dismiss")
    fun dismiss(authentication: Authentication?, @PathVariable kind: String, @PathVariable id: String): DataResponse<TargetResponse> =
        Response.ok(moderation.dismiss(operator(authentication, ModerationPermissions.MANAGE).accountId, kind, id).toResponse())

    @PostMapping("/targets/{kind}/{id}/hide")
    fun hide(authentication: Authentication?, @PathVariable kind: String, @PathVariable id: String): DataResponse<TargetResponse> =
        Response.ok(moderation.hide(operator(authentication, ModerationPermissions.MANAGE).accountId, kind, id).toResponse())

    @PostMapping("/targets/{kind}/{id}/unhide")
    fun unhide(authentication: Authentication?, @PathVariable kind: String, @PathVariable id: String): DataResponse<TargetResponse> =
        Response.ok(moderation.unhide(operator(authentication, ModerationPermissions.MANAGE).accountId, kind, id).toResponse())

    /** 익명 401 · [permission] 없음 403 */
    private fun operator(authentication: Authentication?, permission: String): OperatorRef {
        if (authentication == null || authentication is AnonymousAuthenticationToken || !authentication.isAuthenticated) {
            throw ApplicationException("Authentication required", PlatformErrorCode.UNAUTHORIZED)
        }
        val roles = authentication.authorities.mapNotNull { it.authority?.removePrefix("ROLE_") }.toSet()
        return OperatorRef(authentication.name, roles).also { access.require(it, permission) }
    }
}
