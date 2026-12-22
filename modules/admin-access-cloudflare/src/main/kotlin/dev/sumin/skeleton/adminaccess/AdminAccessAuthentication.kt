package dev.sumin.skeleton.adminaccess

import dev.sumin.skeleton.auth.principal.CurrentPrincipal
import dev.sumin.skeleton.auth.security.AuthPrincipalAuthentication
import dev.sumin.skeleton.auth.security.NonInteractiveAuthentication
import dev.sumin.skeleton.common.authz.ALL_PERMISSIONS
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Access 를 통과한 허용 메일의 운영자 — `name` 은 메일(소문자), 역할 없음.
 * 앱 계정이 아니고 로그인 · 2단계는 Access 가 맡았으므로 [NonInteractiveAuthentication] — 「앱 계정의 사람에게만 거는 문」(재동의 · 2단계 등록)은 건너뛴다.
 */
class AdminAccessAuthentication(email: String) :
    AuthPrincipalAuthentication(CurrentPrincipal(accountId = email)), NonInteractiveAuthentication

/** Access 운영자 본인에 대한 판정은 전권, 나머지(다른 계정 · 다른 인증)는 원래 판정([delegate]) */
class AdminAccessOperatorAccess(private val delegate: OperatorAccess) : OperatorAccess {
    private fun isAccessOperator(ref: OperatorRef) =
        SecurityContextHolder.getContext().authentication.let { it is AdminAccessAuthentication && it.name == ref.accountId }

    override fun permissionsOf(ref: OperatorRef): Set<String> =
        if (isAccessOperator(ref)) setOf(ALL_PERMISSIONS) else delegate.permissionsOf(ref)

    override fun rolesOf(ref: OperatorRef): Set<String> =
        if (isAccessOperator(ref)) emptySet() else delegate.rolesOf(ref)
}
