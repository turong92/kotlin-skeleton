package dev.sumin.skeleton.tagging

import org.springframework.boot.context.properties.ConfigurationProperties

/** 태그 목록은 앱이 정한다 - 종류 · 상한 · 묶음 모두 기본값이 없다. 적은 순서가 보이는 순서다 */
@ConfigurationProperties("skeleton.tagging")
data class TaggingProperties(
    val enabled: Boolean = false,
    val http: Http = Http(),
    val kinds: Map<String, Kind> = emptyMap(),
) {
    /** [publicEndpoint] 가 true 면 목록 경로를 로그인 없이 연다 */
    data class Http(val publicEndpoint: Boolean = false)

    /** 빠진 값은 여기서 막지 않고 null · 빈 값으로 받아, [TagCatalog] 가 어느 자리인지 말하며 멈춘다 */
    data class Kind(val maxPerTarget: Int? = null, val groups: List<Group> = emptyList())

    data class Group(val code: String = "", val label: String = "", val tags: List<Item> = emptyList())

    data class Item(val code: String = "", val label: String = "")
}
