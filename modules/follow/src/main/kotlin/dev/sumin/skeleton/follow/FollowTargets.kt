package dev.sumin.skeleton.follow

import dev.sumin.skeleton.common.FieldValidationException

/** 종류(kind)별로 대상을 아는 곳 - 앱이 빈으로 낸다 */
interface FollowTargetSource {
    /** 이 구현이 다루는 종류 (예: `author`, 꼴은 `[a-z0-9._-]{1,64}`). 종류 하나는 구현 하나만 다룬다 */
    val kinds: Set<String>

    /** [ids] 가운데 [viewerAccountId] 가 지금 볼 수 있는 것. 없는 것과 볼 수 없는 것은 **구별하지 않고** 뺀다 */
    fun visible(viewerAccountId: String, kind: String, ids: Set<String>): Set<String>
}

/** 모인 [FollowTargetSource] 를 종류로 고른다 */
class FollowTargets(sources: List<FollowTargetSource>) {
    private val byKind: Map<String, FollowTargetSource>

    init {
        check(sources.any { it.kinds.isNotEmpty() }) {
            "skeleton.follow.enabled=true needs at least one FollowTargetSource bean that names a kind - the app says what can be followed"
        }
        sources.forEach { source ->
            source.kinds.forEach { check(KIND.matches(it)) { "FollowTargetSource ${source.javaClass.name} names kind '$it' - a kind is ${KIND.pattern}" } }
        }
        val handlers = sources.flatMap { source -> source.kinds.map { it to source } }.groupBy({ it.first }, { it.second })
        val doubled = handlers.filterValues { it.size > 1 }
        check(doubled.isEmpty()) {
            "One kind needs exactly one FollowTargetSource: " + doubled.entries.joinToString { (kind, by) -> "$kind is handled by ${by.map { it.javaClass.name }}" }
        }
        byKind = handlers.mapValues { it.value.single() }
    }

    /** 모르는 종류는 400 */
    fun requireKind(kind: String) {
        source(kind)
    }

    /** 앱 코드가 건넨 종류 - 모르면 요청이 아니라 코드의 잘못이다 */
    fun requireHandled(kind: String) = require(kind in byKind) { "No FollowTargetSource handles kind '$kind'" }

    fun visible(viewerAccountId: String, kind: String, ids: Set<String>): Set<String> =
        if (ids.isEmpty()) emptySet() else source(kind).visible(viewerAccountId, kind, ids)

    private fun source(kind: String) = byKind[kind] ?: throw FieldValidationException("kind", "Unknown", "kind is not known")

    private companion object {
        val KIND = Regex("[a-z0-9._-]{1,64}")
    }
}
