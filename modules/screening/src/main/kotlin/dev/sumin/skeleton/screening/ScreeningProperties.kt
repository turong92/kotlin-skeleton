package dev.sumin.skeleton.screening

import dev.sumin.skeleton.common.authz.DeclaredPermission
import dev.sumin.skeleton.common.authz.PermissionDeclaration
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 말 걸러내기(사전 · 통계 · 거절 기록). 모듈 기본은 꺼짐 - 앱 yml 이 켠다. 사전은 DB 표에 있고 저장소는 `screening-jdbc`.
 * ```yaml
 * skeleton:
 *   screening:
 *     enabled: true
 *     admin: { enabled: true }   # 운영자 경로
 * ```
 */
@ConfigurationProperties("skeleton.screening")
data class ScreeningProperties(
    val enabled: Boolean = false,
    /** 사전어 길이(다듬은 뒤 글자 수) 하한 - 너무 짧은 말은 평범한 글을 막는다 */
    val minTermLength: Int = 2,
    val maxTermLength: Int = 50,
    val admin: Admin = Admin(),
) {
    data class Admin(
        /** true 면 운영자 경로가 열린다 (꺼져 있으면 경로가 없어 404) */
        val enabled: Boolean = false,
        val basePath: String = "/api/v1/admin/screening",
    )
}

/** 운영 권한 - 보기와 바꾸기를 나눈다. 기본으로 받는 역할은 없다 - 전권 역할(`*`)만 */
object ScreeningPermissions {
    const val READ = "screening.read"
    const val MANAGE = "screening.manage"

    fun declaration() = PermissionDeclaration("screening", listOf(DeclaredPermission(READ), DeclaredPermission(MANAGE)))
}
