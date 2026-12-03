package dev.sumin.skeleton.screening.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.CursorResponse
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.ListResponse
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.screening.Screening
import dev.sumin.skeleton.screening.ScreeningPermissions
import java.time.Instant
import java.time.LocalDate
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class TermBody(val kind: String? = null, val term: String? = null)

data class TermResponse(val kind: String, val term: String, val normalized: String)

data class StatResponse(val day: LocalDate, val kind: String, val term: String, val count: Int)

data class RejectionResponse(val id: Long, val ref: String?, val terms: String, val createdAt: Instant)

/**
 * 운영자 경로(`skeleton.screening.admin.enabled=true` 일 때만 - 꺼져 있으면 경로가 없어 404). 보기(`screening.read`)와 바꾸기(`screening.manage`)를
 * 매 호출 판정한다 - 익명 401 · 권한 없음 403. 사전은 DB 표를 그대로 보여 주고, 바꾼 것은 이 인스턴스에서 바로 · 다른 인스턴스에서는 그쪽이 `reload()` 할 때 보인다.
 */
@RestController
@RequestMapping("\${skeleton.screening.admin.base-path:/api/v1/admin/screening}")
class ScreeningAdminController(private val screening: Screening, private val access: OperatorAccess) {
    @GetMapping("/terms")
    fun terms(authentication: Authentication?, @RequestParam(required = false) kind: String?): ListResponse<TermResponse> {
        operator(authentication, ScreeningPermissions.READ)
        return Response.ok(screening.terms(kind).map { TermResponse(it.kind, it.term, it.normalized) })
    }

    @PostMapping("/terms")
    fun addTerm(authentication: Authentication?, @RequestBody body: TermBody): DataResponse<TermResponse> {
        val operator = operator(authentication, ScreeningPermissions.MANAGE)
        val kind = body.kind ?: throw FieldValidationException("kind", "Required", "kind is required")
        val term = body.term ?: throw FieldValidationException("term", "Required", "term is required")
        val row = screening.addTerm(operator.accountId, kind, term)
        return Response.ok(TermResponse(row.kind, row.term, row.normalized))
    }

    @DeleteMapping("/terms")
    fun removeTerm(authentication: Authentication?, @RequestParam kind: String, @RequestParam term: String): ResponseEntity<Void> {
        screening.removeTerm(operator(authentication, ScreeningPermissions.MANAGE).accountId, kind, term)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/stats")
    fun stats(authentication: Authentication?, @RequestParam(defaultValue = "7") days: Int): ListResponse<StatResponse> {
        operator(authentication, ScreeningPermissions.READ)
        return Response.ok(screening.stats(days).map { StatResponse(it.day, it.kind, it.term, it.count) })
    }

    @GetMapping("/rejections")
    fun rejections(authentication: Authentication?, @RequestParam(required = false) cursor: String?, @RequestParam(defaultValue = "50") size: Int): CursorResponse<RejectionResponse> {
        operator(authentication, ScreeningPermissions.READ)
        val page = screening.rejections(cursor, size)
        return Response.ok(page.rows.map { RejectionResponse(it.id, it.ref, it.terms, it.createdAt) }, page.nextCursor)
    }

    /** 익명 401 · [permission] 없음 403 */
    private fun operator(authentication: Authentication?, permission: String): OperatorRef {
        if (authentication == null || authentication is AnonymousAuthenticationToken || !authentication.isAuthenticated) {
            throw ApplicationException("Authentication required", PlatformErrorCode.UNAUTHORIZED)
        }
        val roles = authentication.authorities.mapNotNull { it.authority?.removePrefix("ROLE_") }.toSet()
        return OperatorRef(authentication.name, roles).also { access.require(it, permission) }
    }
}
