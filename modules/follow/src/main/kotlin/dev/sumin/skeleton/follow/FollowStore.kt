package dev.sumin.skeleton.follow

import java.time.Instant

/** 팔로우 한 줄. [accountId] 는 서버 안에만 둔다 - 응답 · 오류 · 로그에 싣지 않는다 */
data class Follow(val accountId: String, val kind: String, val targetId: String, val alert: Boolean, val createdAt: Instant)

/** 목록의 자리 - 이 줄 다음(더 오래된 것, 같은 시각이면 더 작은 id)부터 */
data class FollowCursor(val createdAt: Instant, val targetId: String)

/** 팔로우 저장소 - 구현은 `follow-jdbc` */
interface FollowStore {
    /** 이미 있으면 있던 줄을 그대로 둔다 */
    fun insert(follow: Follow)

    /** 대상 id → 줄. 팔로우하지 않은 것은 없다. 질의는 한 번 */
    fun find(accountId: String, kind: String, targetIds: Collection<String>): Map<String, Follow>

    fun setAlert(accountId: String, kind: String, targetId: String, on: Boolean)

    fun delete(accountId: String, kind: String, targetId: String)

    /** 이 계정의 줄 수 - 모든 종류를 합쳐 */
    fun countOf(accountId: String): Long

    /** 최근 순(시각, 대상 id 모두 내림차순) */
    fun page(accountId: String, kind: String, after: FollowCursor?, limit: Int): List<Follow>

    /** 대상 id → 팔로우한 계정 수. 0 인 것은 없다. 질의는 한 번 */
    fun followers(kind: String, targetIds: Collection<String>): Map<String, Long>

    /** 알림을 켠 계정 id 를 id 순서로 */
    fun alertAudience(kind: String, targetId: String, afterAccountId: String?, limit: Int): List<String>

    fun removeTarget(kind: String, targetId: String)

    fun eraseAccount(accountId: String)
}
