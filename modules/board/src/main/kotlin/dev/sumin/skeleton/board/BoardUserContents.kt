package dev.sumin.skeleton.board

import dev.sumin.skeleton.common.content.UserContent
import dev.sumin.skeleton.common.content.UserContentSource

/** 신고 · 차단이 가리키는 게시판 글의 종류 이름 */
const val BOARD_POST_KIND = "board.post"
const val BOARD_COMMENT_KIND = "board.comment"

/** 밖에서 온 대상 id 를 행 번호로 — 우리가 쓰는 표기 그대로일 때만. "012" · "+12" 를 받아 주면 글 하나에 신고 대상이 여럿 생겨 가리기와 풀기가 어긋난다 */
internal fun boardRowId(id: String): Long? = id.toLongOrNull()?.takeIf { it > 0 && it.toString() == id }

/** 신고(`moderation`) · 차단(`user-block`)이 글 · 댓글을 찾는 고리. 공개된 것만 가리킬 수 있고(차단은 자기 신고로 가려진 것도), 보는 사람이 그 작성자를 차단했는지는 보지 않는다(차단한 뒤에도 신고할 수 있다) */
class BoardUserContents(
    private val posts: PostRepository,
    private val comments: CommentRepository,
    private val policy: BoardPolicy,
    private val authorRules: BoardAuthorRules,
    private val holds: BoardReportHolds = BoardReportHolds.NONE,
) : UserContentSource {
    override val kinds: Set<String> = setOf(BOARD_POST_KIND, BOARD_COMMENT_KIND)

    override fun find(viewerAccountId: String, kind: String, id: String): UserContent? = find(viewerAccountId, kind, id, orHiddenByReports = false)

    override fun findToBlock(viewerAccountId: String, kind: String, id: String): UserContent? = find(viewerAccountId, kind, id, orHiddenByReports = true)

    private fun find(viewerAccountId: String, kind: String, id: String, orHiddenByReports: Boolean): UserContent? {
        val rowId = boardRowId(id) ?: return null
        if (kind == BOARD_POST_KIND) {
            val post = publicPost(viewerAccountId, rowId, orHiddenByReports) ?: return null
            return content(post.authorRef, post.authorId, BoardAuthors.POST_ROW, post.id, post.title + "\n" + post.body)
        }
        val comment = comments.find(rowId) ?: return null
        val open = comment.status == CommentStatus.PUBLISHED ||
            (orHiddenByReports && comment.status == CommentStatus.HIDDEN && hiddenByReports(viewerAccountId, comment.moderatedBy, kind, rowId))
        if (!open) return null
        publicPost(viewerAccountId, comment.postId, orHiddenByReports) ?: return null
        return content(comment.authorRef, comment.authorId, BoardAuthors.COMMENT_ROW, comment.id, comment.body)
    }

    /** 신고로 가려진 글은 공개였을 때 볼 수 있었는지를 묻는다 */
    private fun publicPost(viewerAccountId: String, id: Long, orHiddenByReports: Boolean): Post? {
        val post = posts.find(id) ?: return null
        val open = post.status == PostStatus.PUBLISHED ||
            (orHiddenByReports && post.status == PostStatus.HIDDEN && hiddenByReports(viewerAccountId, post.moderatedBy, BOARD_POST_KIND, id))
        return post.takeIf { open && policy.canViewPost(BoardCaller(viewerAccountId), it.copy(status = PostStatus.PUBLISHED)) }
    }

    /** 보는 사람도 신고해서 가려진 그대로인가 — 신고하지 않은 사람에게는 없는 것이라야 신고로 가려졌다는 사실이 드러나지 않는다. 운영자가 가렸거나 신고를 인정했으면 아니다 */
    private fun hiddenByReports(viewerAccountId: String, by: ModeratedBy?, kind: String, id: Long): Boolean =
        by == ModeratedBy.REPORTS && holds.hiddenByReportOf(viewerAccountId, kind, id)

    /** 비회원 · 지워진 계정은 주인도 작성자도 없다. 아직 프로필로 옮기지 않은 행은 공개 id 가 없으니 차단할 수 없다(계정 id 를 내보내지 않는다) */
    private fun content(authorRef: String?, authorId: String, rowKind: Char, rowId: Long, text: String): UserContent {
        if (BoardAuthors.isGuest(authorId) || BoardAuthors.isDeleted(authorId)) return UserContent(null, null, text)
        val publicId = BoardAuthors.publicId(authorRef, authorId, rowKind, rowId, authorRules.active)
        return UserContent(authorId, publicId.takeUnless { BoardAuthors.isPending(it) }, text)
    }
}
