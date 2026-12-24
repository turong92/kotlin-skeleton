package dev.sumin.skeleton.board

import java.time.Instant

/** 호출자가 볼 수 있는 글과 그 호출자의 차단 목록 — 목록은 처음 물을 때 한 번만 읽는다 */
class ViewedPost(val post: Post, private val blocked: Lazy<Set<String>>) {
    /** 호출자가 이 작성자를 차단했나 */
    fun blocks(authorRef: String?, authorId: String): Boolean = BoardAuthors.key(authorRef, authorId) in blocked.value
}

/** 서비스들이 함께 쓰는 조회 — 게시판 · 글 · 댓글을 찾고, 호출자가 못 보는 것은 없는 것과 같은 404 로 답한다. */
class BoardAccess(
    private val boards: BoardRepository,
    private val posts: PostRepository,
    private val comments: CommentRepository,
    private val policy: BoardPolicy,
    private val blocks: BoardBlocks = BoardBlocks.NONE,
    private val holds: BoardReportHolds = BoardReportHolds.NONE,
) {
    fun board(code: String): Board = boards.find(code) ?: throw BoardException(BoardErrorCode.NOT_FOUND, "Board not found: $code")

    fun post(caller: BoardCaller?, code: String, postId: Long): Post = view(caller, code, postId).post

    /** [post] 와 같고, 이 요청에서 다시 쓸 차단 목록을 함께 준다 */
    fun view(caller: BoardCaller?, code: String, postId: Long): ViewedPost {
        board(code)
        val post = posts.find(postId)
        if (post == null || post.boardCode != code || !policy.canViewPost(caller, post)) {
            throw BoardException(BoardErrorCode.POST_NOT_FOUND, "Post not found: $postId")
        }
        // 자기 글에는 차단을 조회하지 않는다 (자기를 차단할 수 없다)
        val viewed = ViewedPost(post, lazy(LazyThreadSafetyMode.NONE) { blockedBy(caller) })
        if (caller?.accountId != post.authorId && viewed.blocks(post.authorRef, post.authorId)) {
            throw BoardException(BoardErrorCode.POST_NOT_FOUND, "Post not found: $postId")
        }
        return viewed
    }

    /** 이 호출자가 차단한 작성자 키([BoardAuthors.key]) — 부를 때마다 조회한다. 글을 찾는 요청은 [view] 의 것을 쓴다. 로그인하지 않았거나 운영자면 비어 있다(운영자는 전부 봐야 한다) */
    fun blockedBy(caller: BoardCaller?): Set<String> =
        if (caller == null || policy.canModerate(caller)) emptySet() else blocks.of(caller.accountId)

    /**
     * [accountId] 가 이 댓글이나 글의 작성자를 차단했나 — 알림을 보내기 전에 본다. 글쓴이를 차단했으면 알림을 눌러도 글이 404 다.
     * 받는 이의 역할은 모르므로(토큰이 없다) 차단해 둔 운영자에게도 알리지 않는다.
     */
    fun hasBlocked(accountId: String, post: Post, comment: Comment): Boolean {
        val blocked = blocks.of(accountId)
        return BoardAuthors.key(comment.authorRef, comment.authorId) in blocked || BoardAuthors.key(post.authorRef, post.authorId) in blocked
    }

    /**
     * 이미 있는 글 · 댓글을 공개로 바꾸는 쓰기([write])는 모두 여기를 지난다 — 신고 쪽이 아직 숨김이면 409. 누가 가렸는지([ModeratedBy])가 아니라 신고 쪽 상태를 본다:
     * 운영자가 한 번 더 가려도, 글쓴이가 임시저장으로 돌려 두어도 신고는 남아 있다.
     * 쓴 **뒤에도** 묻는다: 그 사이 신고 쪽이 숨김으로 바꿨는데 글이 아직 공개 전이라 가리지 못했을 수 있다. 신고 쪽은 글 행을 잠근 채 커밋하므로 우리 쓰기 뒤에는 그 결과가 보인다.
     * (앱이 서비스를 MySQL 의 REPEATABLE READ 트랜잭션으로 감싸면 뒤 물음이 옛 스냅샷을 읽는다 — 그때는 READ COMMITTED 로 연다)
     */
    fun <T> publishing(kind: String, id: Long, now: Instant, write: () -> T): T {
        requireNotHeldByReports(kind, id)
        val written = write()
        if (holds.held(kind, id)) {
            if (kind == BOARD_POST_KIND) posts.hideByReport(id, now) else comments.hideByReport(id, now)
            throw heldByReports(kind, id)
        }
        return written
    }

    private fun requireNotHeldByReports(kind: String, id: Long) {
        if (holds.held(kind, id)) throw heldByReports(kind, id)
    }

    private fun heldByReports(kind: String, id: Long) =
        BoardException(BoardErrorCode.HIDDEN_BY_REPORTS, "$kind/$id is hidden by reports - dismiss or unhide it in moderation first")

    /** 비회원 글의 비밀 해시 — 비회원 글이 아니면 null */
    fun guestSecretHash(post: Post): String? = if (BoardAuthors.isGuest(post.authorId)) posts.guestSecretHash(post.id) else null

    fun comment(post: Post, commentId: Long): Comment =
        comments.find(commentId)?.takeIf { it.postId == post.id }
            ?: throw BoardException(BoardErrorCode.COMMENT_NOT_FOUND, "Comment not found: $commentId")
}
