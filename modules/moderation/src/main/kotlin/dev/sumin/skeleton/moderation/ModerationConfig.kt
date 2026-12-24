package dev.sumin.skeleton.moderation

import dev.sumin.skeleton.common.ErrorCode
import dev.sumin.skeleton.common.authz.DeclaredPermission
import dev.sumin.skeleton.common.authz.PermissionDeclaration
import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus

/**
 * 신고 접수 · 자동 숨김 · 운영자 처리. 모듈 기본은 꺼짐 - 앱 yml 이 켠다. 저장소는 `moderation-jdbc`.
 * ```yaml
 * skeleton:
 *   moderation:
 *     enabled: true
 *     auto-hide-threshold: 3
 *     admin: { enabled: true }    # 운영자 경로
 * ```
 */
@ConfigurationProperties("skeleton.moderation")
data class ModerationProperties(
    val enabled: Boolean = false,
    /** 세는 신고(서로 다른 신고자)가 이만큼 되면 자동으로 가린다 (1 이상) */
    val autoHideThreshold: Int = 3,
    /** 신고 순간의 글 사본 최대 길이 - 넘으면 자른다 */
    val snapshotMaxLength: Int = 2000,
    val queue: Queue = Queue(),
    val admin: Admin = Admin(),
    val reports: Reports = Reports(),
) {
    /** 로그인한 사람이 신고를 보내는 경로 */
    data class Reports(
        /** true 면 `POST {base-path}` 가 열린다 (꺼져 있으면 경로가 없어 404) */
        val enabled: Boolean = false,
        val basePath: String = "/api/v1/reports",
        /** 받는 사유 - 이 밖의 값은 400 */
        val reasons: List<String> = listOf("spam", "abuse", "sexual", "violence", "privacy", "other"),
        val rateLimit: ReportRateLimit = ReportRateLimit(),
    )

    /** 한 계정이 [window] 동안 보낼 수 있는 신고 수 (거절된 시도도 센다) */
    data class ReportRateLimit(
        val capacity: Int = 20,
        val window: Duration = Duration.ofHours(1),
    )

    data class Queue(
        val defaultLimit: Int = 50,
        val maxLimit: Int = 100,
    )

    data class Admin(
        /** true 면 운영자 경로가 열린다 (꺼져 있으면 경로가 없어 404) */
        val enabled: Boolean = false,
        val basePath: String = "/api/v1/admin/moderation",
    )
}

/** 운영 권한 - 보기와 처리를 나눈다. 기본으로 받는 역할은 없다 - 전권 역할(`*`)만 */
object ModerationPermissions {
    const val READ = "moderation.read"
    const val MANAGE = "moderation.manage"

    fun declaration() = PermissionDeclaration("moderation", listOf(DeclaredPermission(READ), DeclaredPermission(MANAGE)))
}

/** 에러 코드 - `MODERATION.` 로 시작한다 */
enum class ModerationErrorCode(
    override val code: String,
    override val status: HttpStatus,
    override val title: String,
) : ErrorCode {
    /** 앱이 되살릴 수 없다고 표시한 대상을 풀려 했다 */
    NOT_RESTORABLE("MODERATION.NOT_RESTORABLE", HttpStatus.CONFLICT, "Target cannot be restored"),

    /** 자기가 쓴 것을 신고했다 */
    SELF_REPORT("MODERATION.SELF_REPORT", HttpStatus.BAD_REQUEST, "Own content cannot be reported"),
}
