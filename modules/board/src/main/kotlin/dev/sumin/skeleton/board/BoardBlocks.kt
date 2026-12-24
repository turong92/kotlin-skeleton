package dev.sumin.skeleton.board

/**
 * 이 계정이 차단한 작성자들 — 목록 · 상세 · 댓글이 이 사람들의 글을 빼고 보여 준다. 기본은 아무도 없음이고, `user-block` 이 켜져 있으면
 * [dev.sumin.skeleton.board.userblock.BoardUserBlockAutoConfiguration] 이 잇는다. 차단한 사람의 화면만 바뀐다 — 차단당한 사람의 응답은 그대로다.
 */
fun interface BoardBlocks {
    /** [BoardAuthors.key] 와 비교할 작성자 id 들. 요청마다 한 번 부르니 쿼리 한 번이어야 한다 */
    fun of(accountId: String): Set<String>

    companion object {
        val NONE = BoardBlocks { emptySet() }
    }
}
