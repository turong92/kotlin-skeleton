package dev.sumin.skeleton.board

/**
 * 신고 쪽에서 아직 «숨김» 인 글 · 댓글인가 — 그렇다면 게시판에서 바로 공개로 되돌리지 못한다([BoardErrorCode.HIDDEN_BY_REPORTS]).
 * 게시판에서만 풀면 신고 쪽은 숨김으로 남아 새 신고가 쌓여도 다시 가려지지 않는다. 기본은 아무것도 아님이고, `moderation` 이 켜져 있으면
 * [dev.sumin.skeleton.board.moderation.BoardModerationAutoConfiguration] 이 잇는다.
 */
fun interface BoardReportHolds {
    /** [kind] 는 [BOARD_POST_KIND] · [BOARD_COMMENT_KIND] */
    fun held(kind: String, id: Long): Boolean

    /** 숨김이 신고가 쌓여 자동으로 걸린 것이고(운영자가 아직 손대지 않았다) [accountId] 가 그 신고자 중 하나인가 — 그 사람만 이어서 글쓴이를 차단할 수 있다 */
    fun hiddenByReportOf(accountId: String, kind: String, id: Long): Boolean = false

    companion object {
        val NONE = BoardReportHolds { _, _ -> false }
    }
}
