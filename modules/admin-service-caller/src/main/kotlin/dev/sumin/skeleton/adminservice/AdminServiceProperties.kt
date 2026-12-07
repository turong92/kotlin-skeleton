package dev.sumin.skeleton.adminservice

import dev.sumin.skeleton.common.authz.ALL_PERMISSIONS
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 통합 어드민 서버가 이 앱의 운영 경로를 **서비스 자격**으로 대신 부르는 길. 모듈 기본은 꺼짐 - [token] 과 [accountId] 가 모두 있어야 켜진다.
 * ```yaml
 * skeleton:
 *   admin-service:
 *     token: ${ADMIN_SERVICE_TOKEN:}          # 비밀. 어드민 쪽 설정과 같은 값
 *     account-id: ${ADMIN_SERVICE_ACCOUNT_ID:} # 서비스 자격이 행세할 계정 id (비밀 아님)
 *     permissions: [notice.manage]            # 서비스 자격이 가질 권한 전부 - 비면 없음. 전권(*)을 주지 않는다
 *     paths: [/api/v1/admin/story]            # 헤더가 통하는 경로(PathPattern) - 기본은 /api/v1/admin 아래 전부
 * ```
 */
@ConfigurationProperties("skeleton.admin-service")
data class AdminServiceProperties(
    val token: String = "",
    val accountId: String = "",
    val permissions: Set<String> = emptySet(),
    val paths: List<String> = listOf("/api/v1/admin/**"),
) {
    init {
        // 서비스 자격에 전권을 주지 않는다 — 기동 때 바인딩 실패로 거절한다
        require(ALL_PERMISSIONS !in permissions) { "skeleton.admin-service.permissions must not contain '$ALL_PERMISSIONS' (list the permissions one by one)" }
    }

    val enabled: Boolean get() = token.isNotBlank() && accountId.isNotBlank()

    /** 로그 · 바인딩 오류 · 액추에이터에 비밀이 새지 않게 토큰을 가린다 */
    override fun toString() = "AdminServiceProperties(token=${if (token.isBlank()) "" else "****"}, accountId=$accountId, permissions=$permissions, paths=$paths)"
}
