package dev.sumin.skeleton.tagging

import java.time.Instant

/** 저장소 포트. 목록에 있는 코드인지 · 상한은 [ContentTags] 가 이미 봤다 */
interface TagStore {
    /**
     * 대상의 태그를 [tags](중복 없음, 비면 모두 지움)로 바꾼다. 부른 쪽 트랜잭션이 있으면 거기에 묶인다.
     * 같은 대상을 동시에 바꿔도 한쪽 목록이 통째로 남아야 한다.
     */
    fun replace(kind: String, targetId: String, tags: List<String>, at: Instant)

    /** 태그가 있는 대상만 담는다. 질의 한 번 */
    fun find(kind: String, targetIds: Collection<String>): Map<String, Set<String>>

    /** [tag] 가 달린 대상 id 를 id 순서로, [after] 다음부터 */
    fun targets(kind: String, tag: String, after: String?, limit: Int): List<String>

    /** 태그 코드 → 대상 수. 목록에서 빠진 코드도 섞여 있을 수 있다 */
    fun counts(kind: String): Map<String, Long>
}
