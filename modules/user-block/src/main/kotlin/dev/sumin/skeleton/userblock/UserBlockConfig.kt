package dev.sumin.skeleton.userblock

import dev.sumin.skeleton.common.ErrorCode
import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus

/**
 * 사용자 차단. 모듈 기본은 꺼짐 - 앱 yml 이 켠다. 저장소는 `user-block-jdbc`.
 * ```yaml
 * skeleton:
 *   user-block:
 *     enabled: true
 * ```
 */
@ConfigurationProperties("skeleton.user-block")
data class UserBlockProperties(
    val enabled: Boolean = false,
    val basePath: String = "/api/v1/blocks",
    /** 한 계정이 차단할 수 있는 작성자 수 (1~1000). 목록 쿼리에 이만큼의 id 가 실린다 */
    val maxBlocks: Int = 500,
    val rateLimit: BlockRateLimit = BlockRateLimit(),
) {
    /** 한 계정이 [window] 동안 보낼 수 있는 차단 요청 수 (거절된 시도도 센다) */
    data class BlockRateLimit(
        val capacity: Int = 60,
        val window: Duration = Duration.ofHours(1),
    )
}

/** 에러 코드 - `USER_BLOCK.` 로 시작한다 */
enum class UserBlockErrorCode(
    override val code: String,
    override val status: HttpStatus,
    override val title: String,
) : ErrorCode {
    /** 자기가 쓴 것을 가리켰다 */
    SELF_BLOCK("USER_BLOCK.SELF_BLOCK", HttpStatus.BAD_REQUEST, "Own account cannot be blocked"),

    /** 비회원 · 탈퇴한 계정이 쓴 것이라 차단할 사람이 없다 */
    NO_AUTHOR("USER_BLOCK.NO_AUTHOR", HttpStatus.CONFLICT, "Content has no author to block"),

    /** 차단 수가 상한에 닿았다 */
    LIMIT_REACHED("USER_BLOCK.LIMIT_REACHED", HttpStatus.CONFLICT, "Too many blocks"),
}
