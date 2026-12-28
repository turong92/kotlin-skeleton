package dev.sumin.skeleton.dashboard.web

import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.ListResponse
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.openapi.NoContentOperation
import dev.sumin.skeleton.dashboard.DashboardPermissions
import dev.sumin.skeleton.dashboard.DashboardTarget
import dev.sumin.skeleton.dashboard.DashboardTargets
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 검증은 [DashboardTargets] 가 한다 — 빠진 값도 `DASHBOARD.TARGET_INVALID` 로 답하려고 필드가 비어도 받는다(명세에는 `perDay` 필수로 적는다) */
data class DashboardTargetBody(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val perDay: Long? = null,
    val currency: String? = null,
)

/**
 * 타일 목표 — 모두의 값. 읽기 `dashboard.read`, 넣기 · 지우기 `dashboard.manage`. 저장소(`dashboard-jdbc`)가 없으면 셋 다 404 `DASHBOARD.TARGETS_UNAVAILABLE`.
 */
@RestController
@RequestMapping("/api/v1/admin/dashboard/targets")
@Tag(name = "Dashboard")
class DashboardTargetController(private val targets: DashboardTargets, private val access: OperatorAccess) {
    @Operation(summary = "Daily targets of the tiles (dashboard.read)")
    @GetMapping
    fun list(authentication: Authentication?): ListResponse<DashboardTargetItemResponse> {
        access.require(DashboardCallers.operatorOf(authentication), DashboardPermissions.READ)
        return Response.ok(targets.list().map(::item))
    }

    @Operation(summary = "Set the daily target of an additive tile; money tiles take a currency (dashboard.manage)")
    @PutMapping("/{metricKey}")
    fun save(authentication: Authentication?, @PathVariable metricKey: String, @RequestBody body: DashboardTargetBody): DataResponse<DashboardTargetItemResponse> {
        val caller = DashboardCallers.operatorOf(authentication)
        access.require(caller, DashboardPermissions.MANAGE)
        return Response.ok(item(targets.save(metricKey, body.perDay, body.currency, caller!!.accountId)))
    }

    @Operation(summary = "Remove the target of a tile (dashboard.manage)")
    @NoContentOperation
    @DeleteMapping("/{metricKey}")
    fun delete(authentication: Authentication?, @PathVariable metricKey: String): ResponseEntity<Void> {
        access.require(DashboardCallers.operatorOf(authentication), DashboardPermissions.MANAGE)
        targets.delete(metricKey)
        return Response.noContent()
    }

    private fun item(t: DashboardTarget) = DashboardTargetItemResponse(t.metricKey, t.perDay, t.currency, t.updatedBy, t.updatedAt)
}
