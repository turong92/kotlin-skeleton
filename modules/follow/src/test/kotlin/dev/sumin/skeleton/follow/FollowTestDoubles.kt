package dev.sumin.skeleton.follow

import java.time.Instant

/** 시험용 저장소. 순서 · 동시성은 follow-jdbc 가 두 DB 에서 본다 */
class MemoryFollowStore : FollowStore {
    val rows = linkedMapOf<Triple<String, String, String>, Follow>()

    override fun insert(follow: Follow) {
        rows.putIfAbsent(Triple(follow.accountId, follow.kind, follow.targetId), follow)
    }

    override fun find(accountId: String, kind: String, targetIds: Collection<String>) =
        rows.values.filter { it.accountId == accountId && it.kind == kind && it.targetId in targetIds }.associateBy { it.targetId }

    override fun setAlert(accountId: String, kind: String, targetId: String, on: Boolean) {
        rows.computeIfPresent(Triple(accountId, kind, targetId)) { _, row -> row.copy(alert = on) }
    }

    override fun delete(accountId: String, kind: String, targetId: String) {
        rows.remove(Triple(accountId, kind, targetId))
    }

    override fun countOf(accountId: String) = rows.values.count { it.accountId == accountId }.toLong()

    override fun page(accountId: String, kind: String, after: FollowCursor?, limit: Int) =
        rows.values.filter { it.accountId == accountId && it.kind == kind }
            .sortedWith(compareByDescending<Follow> { it.createdAt }.thenByDescending { it.targetId })
            .filter { after == null || it.createdAt < after.createdAt || (it.createdAt == after.createdAt && it.targetId < after.targetId) }
            .take(limit)

    override fun followers(kind: String, targetIds: Collection<String>) =
        rows.values.filter { it.kind == kind && it.targetId in targetIds }.groupingBy { it.targetId }.eachCount().mapValues { it.value.toLong() }

    override fun alertAudience(kind: String, targetId: String, afterAccountId: String?, limit: Int) =
        rows.values.filter { it.kind == kind && it.targetId == targetId && it.alert && it.accountId > afterAccountId.orEmpty() }
            .map { it.accountId }.sorted().take(limit)

    override fun removeTarget(kind: String, targetId: String) {
        rows.values.removeIf { it.kind == kind && it.targetId == targetId }
    }

    override fun eraseAccount(accountId: String) {
        rows.values.removeIf { it.accountId == accountId }
    }
}

/** [hidden] 에 든 id 만 볼 수 없다 */
class TestTargets(override val kinds: Set<String> = setOf("author"), val hidden: MutableSet<String> = mutableSetOf()) : FollowTargetSource {
    override fun visible(viewerAccountId: String, kind: String, ids: Set<String>) = ids - hidden
}

val T0: Instant = Instant.parse("2026-01-02T03:04:05Z")
