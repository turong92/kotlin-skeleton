package dev.sumin.skeleton.screening

/** 검사 결과 - 종류마다 걸린 사전어(다듬은 꼴). 걸린 게 없으면 [isClean] */
data class ScreeningResult(val hits: Map<String, List<String>>) {
    val isClean: Boolean get() = hits.isEmpty()

    fun hits(kind: String): List<String> = hits[kind].orEmpty()
}

/**
 * 메모리 사전 - 종류(문자열 코드)마다 다듬은 사전어 목록. [replace] 가 통째로 바꾸므로 읽는 쪽은 늘 한 벌을 본다.
 * 사전어는 글과 같은 방식([ScreenText.normalize])으로 다듬어 두고, 글은 [ScreenText.views] 로 풀어 본 것 중 하나라도 사전어를 품으면 걸린다.
 */
class ScreeningDictionary(initial: Map<String, List<String>> = emptyMap()) {
    @Volatile
    private var lists: Map<String, List<String>> = prepare(initial)

    fun replace(terms: Map<String, List<String>>) {
        lists = prepare(terms)
    }

    /** [deep] 가 false 면 기본 보기만 본다(비틀어 쓴 말은 안 풀어 본다) */
    fun check(text: String, deep: Boolean = true): ScreeningResult {
        val views = if (deep) ScreenText.views(text) else listOf(ScreenText.normalize(text))
        val hits = lists.mapValues { (_, terms) -> terms.filter { term -> views.any { term in it } } }.filterValues { it.isNotEmpty() }
        return ScreeningResult(hits)
    }

    private fun prepare(terms: Map<String, List<String>>): Map<String, List<String>> =
        terms.mapValues { (_, list) -> list.map(ScreenText::normalize).filter { it.isNotEmpty() }.distinct() }
}
