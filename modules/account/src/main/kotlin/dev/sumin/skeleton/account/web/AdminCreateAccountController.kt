package dev.sumin.skeleton.account.web

import dev.sumin.skeleton.account.AdminService
import dev.sumin.skeleton.account.authz.AccountPermissions
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.openapi.CreatedOperation
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import java.net.URI
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 운영자의 계정 만들기 — 비밀번호 해시([dev.sumin.skeleton.account.PasswordCredentials])와 규칙([dev.sumin.skeleton.account.PasswordRules]) 포트가 **둘 다** 있을 때만 등록된다
 * (없으면 이 경로가 없다). 권한 `account.create`. [AccountWebAutoConfiguration] 이 등록한다.
 */
@RestController
@RequestMapping("/api/v1/admin/accounts")
@Tag(name = "Account admin")
class AdminCreateAccountController(private val callers: AccountCallers, private val admin: AdminService) {
    @Operation(
        summary = "Create an email + password account (email counts as verified, no mail is sent)",
        description = "400 on a malformed address or a password the rules refuse (errors list the violations); 409 ACCOUNT.EMAIL_TAKEN when the address is taken or blocked.",
    )
    @CreatedOperation
    @PostMapping
    fun create(authentication: Authentication?, @Valid @RequestBody request: AdminCreateAccountRequest): ResponseEntity<DataResponse<AdminAccountResponse>> {
        val caller = callers.requirePermission(authentication, AccountPermissions.CREATE)
        val created = admin.createAccount(caller.accountId, request.email!!, request.password!!)
        return Response.created(URI.create("/api/v1/admin/accounts/${created.id}"), created.toAdminResponse(admin.loginIdEnabled))
    }
}
