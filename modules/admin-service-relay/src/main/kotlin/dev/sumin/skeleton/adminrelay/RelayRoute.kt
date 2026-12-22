package dev.sumin.skeleton.adminrelay

/** 허용 규칙 하나 — [method] 와 경로 머리 뒤 꼬리 [pattern](`{x}` 는 마디 한 칸)이 맞고 [permission] 이 있어야 넘긴다 */
class RelayRule(val method: String, val pattern: String, val permission: String) {
    private val parts = pattern.removePrefix("/").split('/')

    fun matches(method: String, tail: String): Boolean {
        if (this.method != method) return false
        val segments = tail.removePrefix("/").split('/')
        return tail.isNotEmpty() && segments.size == parts.size && parts.indices.all { parts[it].startsWith("{") || parts[it] == segments[it] }
    }
}

/** 규칙에 든 앱 쪽 경로와 그 규칙의 권한 이름 */
class RelayMatch(val target: String, val permission: String)

/**
 * 바깥 경로 머리 [from] 아래를 앱 쪽 [to] 아래로 넘긴다. [rules] 중 하나와 method · 꼬리가 맞는 것만 열린다(허용 목록).
 * 새는 모양(`..` · `.` · 빈 마디 · `%` 인코딩 · `;` · `\` 등)은 어느 규칙과도 맞지 않는다.
 */
class RelayRoute(private val from: String, private val to: String, val rules: List<RelayRule>) {
    init {
        require(rules.isNotEmpty()) { "RelayRoute $from needs at least one RelayRule" }
    }

    /** HEAD 는 GET 규칙을 따른다. [path] 는 디코드하지 않은 요청 경로다 */
    fun resolve(method: String, path: String): RelayMatch? {
        if (!path.startsWith("$from/")) return null
        val tail = path.substring(from.length)
        if (!tail.substring(1).split('/').all(::safeSegment)) return null
        val rule = rules.firstOrNull { it.matches(if (method == "HEAD") "GET" else method, tail) } ?: return null
        return RelayMatch(to + tail, rule.permission)
    }

    private fun safeSegment(segment: String) = segment.isNotEmpty() && segment != "." && segment != ".." && segment.all { it in SAFE }

    private companion object {
        val SAFE = ('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('-', '_', '.', '~', ':', '@')
    }
}
