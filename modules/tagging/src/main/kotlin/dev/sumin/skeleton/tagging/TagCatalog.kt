package dev.sumin.skeleton.tagging

data class Tag(val code: String, val label: String)

data class TagGroup(val code: String, val label: String, val tags: List<Tag>)

/** 설정에서 읽은 목록. 틀린 곳이 있으면 어느 자리인지 말하고 만들어지지 않는다 */
internal class TagCatalog(properties: TaggingProperties) {
    /** [tags] 는 적은 순서를 지킨다 */
    class Kind(val maxPerTarget: Int, val groups: List<TagGroup>) {
        val tags: Map<String, Tag> = groups.flatMap { it.tags }.associateBy { it.code }
    }

    private val kinds: Map<String, Kind>

    init {
        check(properties.kinds.isNotEmpty()) { "$KINDS must list at least one kind when skeleton.tagging.enabled=true" }
        kinds = properties.kinds.mapValues { (name, kind) -> read(name, kind) }
    }

    fun find(kind: String): Kind? = kinds[kind]

    private fun read(name: String, kind: TaggingProperties.Kind): Kind {
        check(KIND.matches(name)) { "$KINDS: kind \"$name\" must match ${KIND.pattern}" }
        val at = "$KINDS.$name"
        val max = checkNotNull(kind.maxPerTarget) { "$at.max-per-target is required - it has no default" }
        check(max >= 1) { "$at.max-per-target must be at least 1 but is $max" }
        check(kind.groups.isNotEmpty()) { "$at.groups must have at least one group" }
        val groupCodes = mutableSetOf<String>()
        val tagCodes = mutableSetOf<String>()
        return Kind(max, kind.groups.mapIndexed { g, group ->
            val groupAt = "$at.groups[$g]"
            checkNamed(groupAt, group.code, group.label, groupCodes)
            check(group.tags.isNotEmpty()) { "$groupAt.tags must have at least one tag" }
            TagGroup(group.code, group.label, group.tags.mapIndexed { t, tag ->
                checkNamed("$groupAt.tags[$t]", tag.code, tag.label, tagCodes)
                Tag(tag.code, tag.label)
            })
        })
    }

    private fun checkNamed(at: String, code: String, label: String, seen: MutableSet<String>) {
        check(CODE.matches(code)) { "$at.code \"$code\" must match ${CODE.pattern}" }
        check(label.isNotBlank() && label.length <= MAX_LABEL) { "$at.label must be 1 to $MAX_LABEL characters" }
        check(seen.add(code)) { "$at.code \"$code\" is already used in this kind" }
    }

    private companion object {
        const val KINDS = "skeleton.tagging.kinds"
        const val MAX_LABEL = 40
        val KIND = Regex("[a-z0-9._-]{1,64}")
        val CODE = Regex("[a-z0-9_]{1,40}")
    }
}
