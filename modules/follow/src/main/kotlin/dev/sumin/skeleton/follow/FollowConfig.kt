package dev.sumin.skeleton.follow

import dev.sumin.skeleton.common.ErrorCode
import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus

/** 모듈 기본은 꺼짐 - 앱 yml 이 켠다. 저장소는 `follow-jdbc` */
@ConfigurationProperties("skeleton.follow")
data class FollowProperties(
    val enabled: Boolean = false,
    /** 한 계정이 팔로우할 수 있는 대상 수(모든 종류를 합쳐). 기본값이 없다 - 빠지면 [FollowAutoConfiguration] 이 말하며 멈춘다 */
    val maxPerAccount: Int? = null,
    val rateLimit: FollowRateLimit = FollowRateLimit(),
) {
    /** 한 계정이 [window] 동안 보낼 수 있는 팔로우 요청 수 (거절된 시도도 센다) */
    data class FollowRateLimit(
        val capacity: Int = 60,
        val window: Duration = Duration.ofHours(1),
    )
}

/** 에러 코드 - `FOLLOW.` 로 시작한다 */
enum class FollowErrorCode(
    override val code: String,
    override val status: HttpStatus,
    override val title: String,
) : ErrorCode {
    /** 팔로우하지 않은 대상의 알림을 바꾸려 했다 */
    NOT_FOLLOWING("FOLLOW.NOT_FOLLOWING", HttpStatus.CONFLICT, "Not following"),

    /** 팔로우 수가 상한에 닿았다 */
    LIMIT_REACHED("FOLLOW.LIMIT_REACHED", HttpStatus.CONFLICT, "Too many follows"),
}
