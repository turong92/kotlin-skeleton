package dev.sumin.skeleton.common.content

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.PlatformErrorCode

/**
 * 사람이 쓴 것 하나 — 신고하거나 그 작성자를 차단하려고 가리킨 대상. **서버 안에서만 쓴다**: [ownerAccountId] 를 응답에 싣지 않는다.
 */
data class UserContent(
    /** 쓴 계정. 비회원 · 탈퇴한 계정처럼 가리킬 계정이 없으면 null (신고는 되고 차단은 안 된다) */
    val ownerAccountId: String?,
    /** 화면에 나가는 공개 작성자 id. 차단은 이 id 에 건다. 가리킬 작성자가 없으면 null */
    val authorId: String?,
    /** 신고와 함께 남길 사본 (제목 · 본문 — 길면 받는 쪽이 자른다) */
    val snapshot: String? = null,
)

/**
 * 종류(kind)별로 대상을 찾아 주는 고리 — 글을 들고 있는 모듈이나 앱이 빈으로 낸다. 신고(`moderation`)와 차단(`user-block`)이 같은 구현을 쓴다.
 * 서로의 타입을 모르고 만나는 자리라서 platform 에 있다 ([dev.sumin.skeleton.common.author.AuthorDirectory] 와 같은 방식).
 */
interface UserContentSource {
    /** 이 구현이 다루는 종류 (예: `board.post`). 종류 하나는 구현 하나만 다룬다 */
    val kinds: Set<String>

    /**
     * [viewerAccountId] 가 볼 수 있는 대상이면 돌려준다. 없거나 볼 수 없으면 **구별하지 않고** null.
     * 보는 사람이 작성자를 차단했다는 이유로 null 을 주지 않는다 — 차단한 뒤에도 신고할 수 있고, 같은 글로 다시 차단해도 된다.
     */
    fun find(viewerAccountId: String, kind: String, id: String): UserContent?

    /**
     * 작성자를 차단하려고 찾는다. [find] 가 주는 것에 더해, **신고가 쌓여 자동으로 가려진 것**도 이 사람이 신고했고 가려지기 전에 볼 수 있었으면 준다 -
     * 자기 신고로 방금 가려진 글의 글쓴이를 이어서 차단할 수 있게. 신고하지 않은 사람에게는 null(가려졌다는 사실을 알리지 않는다).
     * 가려진 것을 신고할 수는 없으니 [find] 와 나눈다.
     */
    fun findToBlock(viewerAccountId: String, kind: String, id: String): UserContent? = find(viewerAccountId, kind, id)
}

/** 모인 [UserContentSource] 를 종류로 고른다 — 모르는 종류는 400, 없거나 못 보는 대상은 404 */
class UserContents(sources: List<UserContentSource>) {
    private val byKind: Map<String, UserContentSource> = sources.flatMap { source -> source.kinds.map { it to source } }
        .also { pairs ->
            val doubled = pairs.groupBy { it.first }.filterValues { it.size > 1 }.keys
            check(doubled.isEmpty()) { "More than one UserContentSource handles $doubled" }
        }.toMap()

    fun require(viewerAccountId: String, kind: String, id: String): UserContent = found(source(kind).find(viewerAccountId, kind, id))

    /** 차단할 때 - [UserContentSource.findToBlock] */
    fun requireToBlock(viewerAccountId: String, kind: String, id: String): UserContent = found(source(kind).findToBlock(viewerAccountId, kind, id))

    private fun source(kind: String) = byKind[kind] ?: throw FieldValidationException("kind", "Unknown", "kind is not known")

    private fun found(content: UserContent?) = content ?: throw ApplicationException("Content not found", PlatformErrorCode.NOT_FOUND)
}
