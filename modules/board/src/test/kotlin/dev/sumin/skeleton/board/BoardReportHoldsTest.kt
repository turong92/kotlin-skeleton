package dev.sumin.skeleton.board

import kotlin.test.Test
import kotlin.test.assertEquals

/** 신고로 가려진 것과 운영자가 가린 것은 글쓴이 · 글 주인이 어떤 순서로 눌러도 다시 보이지 않는다 */
class BoardReportHoldsTest {
    /** 신고 쪽에 물을 때마다 불린다 — 물음과 쓰기 사이에 끼어드는 일도 여기서 만든다 */
    private var held: () -> Boolean = { false }
    private val h = ServiceHarness(holds = BoardReportHolds { _, _ -> held() }, settings = BoardSettings(ownerModeratesComments = true))

    private fun set(id: Long, status: PostStatus) = h.postService.update(owner, "general", id, UpdatePost(null, null, null, status))
    private fun status(id: Long) = h.posts.find(id)!!.status

    @Test
    fun `a draft held by reports cannot be published until the reports let go, and stays a draft meanwhile`() {
        val id = h.newPost().id
        set(id, PostStatus.DRAFT)
        held = { true }
        assertEquals(BoardErrorCode.HIDDEN_BY_REPORTS, h.failure { set(id, PostStatus.PUBLISHED) })
        assertEquals(PostStatus.DRAFT, status(id))
        h.postService.update(owner, "general", id, UpdatePost(null, "still editable", null, null))

        held = { false }
        assertEquals(PostStatus.DRAFT, status(id))
        set(id, PostStatus.PUBLISHED)
        assertEquals(PostStatus.PUBLISHED, status(id))
    }

    @Test
    fun `reports that hide while the author publishes win`() {
        val id = h.newPost(status = PostStatus.DRAFT).id
        var asked = 0
        held = { asked++ > 0 }
        assertEquals(BoardErrorCode.HIDDEN_BY_REPORTS, h.failure { set(id, PostStatus.PUBLISHED) })
        assertEquals(PostStatus.HIDDEN, status(id))
        assertEquals(ModeratedBy.REPORTS, h.posts.find(id)!!.moderatedBy)
    }

    @Test
    fun `an operator who hides the post while its author saves it as public wins`() {
        val id = h.newPost().id
        held = { h.posts.update(id, PostChange(status = PostStatus.HIDDEN, moderatedBy = ModeratedBy.MODERATOR), T0); false }
        assertEquals(BoardErrorCode.FORBIDDEN, h.failure { set(id, PostStatus.PUBLISHED) })
        assertEquals(PostStatus.HIDDEN, status(id))
    }

    @Test
    fun `an operator who hides the comment while the post owner approves it wins`() {
        val post = h.newPost().id
        val id = h.commentService.create(other, "general", post, null, "text").comment.id
        held = { h.comments.setStatus(id, CommentStatus.HIDDEN, T0, ModeratedBy.MODERATOR); false }
        assertEquals(BoardErrorCode.FORBIDDEN, h.failure { h.commentService.moderate(owner, "general", post, id, CommentStatus.PUBLISHED) })
        assertEquals(CommentStatus.HIDDEN, h.comments.find(id)!!.status)
    }
}
