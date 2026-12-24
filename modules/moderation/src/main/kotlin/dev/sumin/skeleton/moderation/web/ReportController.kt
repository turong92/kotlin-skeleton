package dev.sumin.skeleton.moderation.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.openapi.NoContentOperation
import dev.sumin.skeleton.moderation.ContentReports
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class ReportRequest(
    /** 대상의 종류 (예: `board.post`) */
    @field:NotBlank @field:Size(max = 64) val kind: String,
    @field:NotBlank @field:Size(max = 128) val id: String,
    /** `skeleton.moderation.reports.reasons` 중 하나 */
    @field:NotBlank @field:Size(max = 64) val reason: String,
    /** 운영자에게 남기는 말 (선택, 500자) */
    val note: String? = null,
)

/** 사용자 신고(`skeleton.moderation.reports.enabled=true` 일 때만 - 꺼져 있으면 경로가 없어 404). 받으면 언제나 204 - 재신고 · 이미 가려짐을 구별해 주지 않는다 */
@RestController
@RequestMapping("\${skeleton.moderation.reports.base-path:/api/v1/reports}")
class ReportController(private val reports: ContentReports) {
    @PostMapping
    @NoContentOperation
    fun report(authentication: Authentication?, @Valid @RequestBody request: ReportRequest): ResponseEntity<Void> {
        if (authentication == null || !authentication.isAuthenticated || authentication is AnonymousAuthenticationToken) {
            throw ApplicationException("Sign in to report", PlatformErrorCode.UNAUTHORIZED)
        }
        reports.report(authentication.name, request.kind, request.id, request.reason, request.note)
        return Response.noContent()
    }
}
