package dev.sumin.skeleton.adminservice

import dev.sumin.skeleton.auth.principal.CurrentPrincipal
import dev.sumin.skeleton.auth.security.AuthPrincipalAuthentication
import dev.sumin.skeleton.auth.security.NonInteractiveAuthentication
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import org.springframework.security.core.context.SecurityContextHolder

object AdminServiceHeaders {
    const val TOKEN = "X-Admin-Service-Token"
    const val OPERATOR = "X-Admin-Operator"
}

/**
 * 서비스 자격으로 인증된 요청 — 역할 없음. `name` 은 설정된 계정 id, [operator] 는 감사용으로 헤더에 실려 온 운영자 표시.
 * 사람이 아니라 프로그램의 자격이라 [NonInteractiveAuthentication] 이다 — 재동의 · 2단계 인증 같은 「사람에게만 거는 문」은 이 표지(또는 이 클래스)를 읽어 건너뛴다.
 */
class AdminServiceAuthentication(accountId: String, val operator: String) :
    AuthPrincipalAuthentication(CurrentPrincipal(accountId = accountId)), NonInteractiveAuthentication

/**
 * 서비스 자격 요청이면 권한을 [permissions] 로 못 박고(계정에 저장된 역할을 보지 않는다), 나머지는 원래 판정([delegate])에 맡긴다.
 * 서비스 자격 본인(설정된 계정)에 대한 판정일 때만 못 박는다 - 다른 계정을 묻는 판정은 원래대로.
 */
class AdminServiceOperatorAccess(private val delegate: OperatorAccess, private val permissions: () -> Set<String>) : OperatorAccess {
    private fun isServiceCaller(ref: OperatorRef) =
        SecurityContextHolder.getContext().authentication.let { it is AdminServiceAuthentication && it.name == ref.accountId }

    override fun permissionsOf(ref: OperatorRef): Set<String> =
        if (isServiceCaller(ref)) permissions().toSortedSet() else delegate.permissionsOf(ref)

    override fun rolesOf(ref: OperatorRef): Set<String> =
        if (isServiceCaller(ref)) emptySet() else delegate.rolesOf(ref)
}
