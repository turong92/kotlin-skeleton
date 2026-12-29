package dev.sumin.skeleton.tagging

import java.time.Instant

/** 저장 규칙은 tagging-jdbc 의 DB 시험이 본다 - 여기서는 목록 규칙과 HTTP 만 */
class MemoryTagStore : TagStore {
    val rows = sortedMapOf<String, Set<String>>()

    override fun replace(kind: String, targetId: String, tags: List<String>, at: Instant) {
        rows[targetId] = tags.toSet()
    }

    override fun find(kind: String, targetIds: Collection<String>) = rows.filterKeys { it in targetIds }

    override fun targets(kind: String, tag: String, after: String?, limit: Int) =
        rows.filter { tag in it.value && (after == null || it.key > after) }.keys.take(limit)

    override fun counts(kind: String) = rows.values.flatten().groupingBy { it }.eachCount().mapValues { it.value.toLong() }
}
