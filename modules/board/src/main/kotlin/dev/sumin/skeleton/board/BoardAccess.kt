package dev.sumin.skeleton.board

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

    fun post(caller: BoardCaller?, code: String, postId: Long): Post {
        board(code)
        val post = posts.find(postId)
        if (post == null || post.boardCode != code || !policy.canViewPost(caller, post)) {
            throw BoardException(BoardErrorCode.POST_NOT_FOUND, "Post not found: $postId")
        }
        // 자기 글에는 차단을 조회하지 않는다 (자기를 차단할 수 없다)
        if (caller?.accountId != post.authorId && BoardAuthors.key(post.authorRef, post.authorId) in blockedBy(caller)) {
            throw BoardException(BoardErrorCode.POST_NOT_FOUND, "Post not found: $postId")
        }
        return post
    }

    /** 이 호출자가 차단한 작성자 키([BoardAuthors.key]) — 부를 때마다 조회하니 한 요청에서 한 번만 부른다. 로그인하지 않았거나 운영자면 비어 있다(운영자는 전부 봐야 한다) */
    fun blockedBy(caller: BoardCaller?): Set<String> =
        if (caller == null || policy.canModerate(caller)) emptySet() else blocks.of(caller.accountId)

    /** [accountId] 가 이 댓글의 작성자를 차단했나 — 알림을 보내기 전에 본다 */
    fun hasBlocked(accountId: String, comment: Comment): Boolean = BoardAuthors.key(comment.authorRef, comment.authorId) in blocks.of(accountId)

    /** 공개로 되돌리기 전에 부른다 — 신고 쪽이 아직 숨김이면 409. 누가 가렸는지([ModeratedBy])가 아니라 신고 쪽 상태를 본다: 운영자가 한 번 더 가려도 신고는 남아 있다 */
    fun requireNotHeldByReports(kind: String, id: Long) {
        if (holds.held(kind, id)) throw BoardException(BoardErrorCode.HIDDEN_BY_REPORTS, "$kind/$id is hidden by reports - dismiss or unhide it in moderation first")
    }

    /** 비회원 글의 비밀 해시 — 비회원 글이 아니면 null */
    fun guestSecretHash(post: Post): String? = if (BoardAuthors.isGuest(post.authorId)) posts.guestSecretHash(post.id) else null

    fun comment(post: Post, commentId: Long): Comment =
        comments.find(commentId)?.takeIf { it.postId == post.id }
            ?: throw BoardException(BoardErrorCode.COMMENT_NOT_FOUND, "Comment not found: $commentId")
}
