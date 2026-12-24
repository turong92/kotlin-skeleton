package dev.sumin.skeleton.userblock

import java.time.Instant

/**
 * 차단 한 줄. [blockedAuthorId] 는 화면에 나가는 공개 작성자 id, [blockedAccountId] 는 탈퇴 때 지우려고 서버 안에만 두는 계정 id.
 * 둘 다 응답에 싣지 않는다 - 밖에는 [id] 만 나간다.
 */
data class UserBlock(
    val id: String,
    val blockerId: String,
    val blockedAccountId: String,
    val blockedAuthorId: String,
    val createdAt: Instant,
)

/** 저장 포트 - 구현은 `user-block-jdbc` */
interface UserBlockStore {
    /** 넣고, 저장된 줄을 돌려준다. 같은 (차단한 계정, 작성자)가 이미 있으면 그 줄을 그대로 돌려준다 - 동시에 두 번 와도 줄은 하나 */
    fun insert(block: UserBlock): UserBlock

    fun find(blockerId: String, blockedAuthorId: String): UserBlock?

    /** 최근 차단 순 */
    fun page(blockerId: String, offset: Int, size: Int): List<UserBlock>

    fun count(blockerId: String): Long

    /** [blockerId] 의 줄일 때만 지운다 */
    fun delete(blockerId: String, id: String)

    fun blockedAuthorIds(blockerId: String): Set<String>

    /** [authorIds] 가운데 [blockerId] 가 차단한 것 */
    fun blockedAmong(blockerId: String, authorIds: Collection<String>): Set<String>

    /** 이 계정이 건 차단과 이 계정에 걸린 차단을 모두 지우고 지운 수를 돌려준다 */
    fun eraseAccount(accountId: String): Int
}

/** 글을 보여 주는 모듈이 읽는 곳 - 요청 하나에 한 번만 묻는다 */
class BlockedAuthors(private val store: UserBlockStore) {
    /** [blockerId] 가 차단한 공개 작성자 id 전부 (상한 `skeleton.user-block.max-blocks`) - 쪽 나눔 쿼리에서 빼려고 쓴다 */
    fun all(blockerId: String): Set<String> = store.blockedAuthorIds(blockerId)

    /** 읽어 온 [authorIds] 가운데 차단한 것만 */
    fun among(blockerId: String, authorIds: Collection<String>): Set<String> =
        if (authorIds.isEmpty()) emptySet() else store.blockedAmong(blockerId, authorIds.toSet())
}
