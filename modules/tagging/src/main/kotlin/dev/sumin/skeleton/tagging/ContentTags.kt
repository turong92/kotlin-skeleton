package dev.sumin.skeleton.tagging

import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.time.TimeProvider

/**
 * 정해 둔 목록의 태그를 `(kind, id)` 대상에 단다. 대상이 있는지 · 바꿔도 되는 사람인지 · 공개인지는 부르는 앱이 본다.
 * 사용자가 고른 코드가 틀리면 400(`errors[].field=tags`), 설정에 없는 종류나 길이를 넘는 id 는 앱의 실수라 [IllegalArgumentException].
 */
class ContentTags(private val store: TagStore, properties: TaggingProperties, private val time: TimeProvider) {
    private val catalog = TagCatalog(properties)

    /** 화면에 보일 목록. 모르는 종류면 null */
    fun groups(kind: String): List<TagGroup>? = catalog.find(kind)?.groups

    /** 통째로 바꾸고 바뀐 뒤의 태그를 목록 순서로 돌려준다. 부른 쪽 트랜잭션이 있으면 거기에 묶인다 */
    fun replace(kind: String, id: String, codes: Collection<String>): List<Tag> {
        val known = known(kind)
        checkId(id)
        val chosen = codes.toSet()
        if (!known.tags.keys.containsAll(chosen)) throw FieldValidationException("tags", "Unknown", "tags has a code that is not in the list")
        if (chosen.size > known.maxPerTarget) throw FieldValidationException("tags", "Size", "at most ${known.maxPerTarget} tags")
        val ordered = known.tags.values.filter { it.code in chosen }
        store.replace(kind, id, ordered.map { it.code }, time.now())
        return ordered
    }

    fun of(kind: String, id: String): List<Tag> = of(kind, listOf(id)).getValue(id)

    /** 물은 id 가 모두 열쇠로 있다 (없으면 빈 목록) */
    fun of(kind: String, ids: Collection<String>): Map<String, List<Tag>> {
        val known = known(kind)
        val found = store.find(kind, ids.toSet())
        return ids.associateWith { id -> found[id].orEmpty().let { mine -> known.tags.values.filter { it.code in mine } } }
    }

    /** id 순서. 다음 쪽은 마지막 id 를 [after] 로. 목록에 없는 코드면 빈 목록 */
    fun targets(kind: String, code: String, after: String?, limit: Int): List<String> {
        require(limit >= 1) { "limit must be at least 1" }
        return if (code in known(kind).tags) store.targets(kind, code, after, limit) else emptyList()
    }

    /** 목록 순서의 태그 코드 → 대상 수(없으면 0). 공개 여부를 가리지 않은 원본 숫자다 */
    fun counts(kind: String): Map<String, Long> {
        val known = known(kind)
        val counted = store.counts(kind)
        return known.tags.keys.associateWith { counted[it] ?: 0L }
    }

    /** 대상이 지워질 때 앱이 부른다 */
    fun remove(kind: String, id: String) {
        known(kind)
        checkId(id)
        store.replace(kind, id, emptyList(), time.now())
    }

    private fun known(kind: String) = requireNotNull(catalog.find(kind)) { "skeleton.tagging.kinds has no kind \"$kind\"" }

    /** 앞뒤 공백은 MySQL 이 끝 공백을 무시하고 비교해 다른 대상과 섞인다 */
    private fun checkId(id: String) = require(id.isNotEmpty() && id == id.trim() && id.length <= MAX_ID) { "target id must be 1 to $MAX_ID characters without surrounding spaces" }

    private companion object {
        const val MAX_ID = 128
    }
}
