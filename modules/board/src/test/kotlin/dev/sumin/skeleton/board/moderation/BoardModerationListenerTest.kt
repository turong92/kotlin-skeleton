package dev.sumin.skeleton.board.moderation

import dev.sumin.skeleton.board.BOARD_COMMENT_KIND
import dev.sumin.skeleton.board.BOARD_POST_KIND
import dev.sumin.skeleton.board.BoardEvent
import dev.sumin.skeleton.board.BoardEventListener
import dev.sumin.skeleton.board.BoardEvents
import dev.sumin.skeleton.board.CommentStatus
import dev.sumin.skeleton.board.CommentStatusChanged
import dev.sumin.skeleton.board.ModeratedBy
import dev.sumin.skeleton.board.PostStatus
import dev.sumin.skeleton.board.PostStatusChanged
import dev.sumin.skeleton.board.ServiceHarness
import dev.sumin.skeleton.board.T0
import dev.sumin.skeleton.board.moderator
import dev.sumin.skeleton.board.other
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.moderation.HiddenBy
import dev.sumin.skeleton.moderation.ModerationStatus
import dev.sumin.skeleton.moderation.ModerationTarget
import kotlin.test.Test
import kotlin.test.assertEquals

/** 신고 처리가 글 · 댓글의 공개 상태를 맞춘다 - 자기가 가린 것만 되살린다 */
class BoardModerationListenerTest {
    private val h = ServiceHarness()
    private val heard = mutableListOf<BoardEvent>()
    private val listener = BoardModerationListener(
        h.posts, h.comments, h.revisionRepo, BoardEvents { listOf(BoardEventListener { heard += it }) }, TimeProvider.fixed(T0),
    )

    private fun tell(kind: String, id: Any, status: ModerationStatus) = listener.changed(
        ModerationTarget(kind, id.toString(), status, HiddenBy.AUTO.takeIf { status == ModerationStatus.HIDDEN }, true, null, T0, null),
    )

    private fun hide(kind: String, id: Any) = tell(kind, id, ModerationStatus.HIDDEN)
    private fun open(kind: String, id: Any) = tell(kind, id, ModerationStatus.OPEN)
    private fun post(id: Long) = h.posts.find(id)!!
    private fun comment(id: Long) = h.comments.find(id)!!

    @Test
    fun `a reported post is hidden once and comes back when the reports are dismissed`() {
        val id = h.newPost().id
        hide(BOARD_POST_KIND, id)
        hide(BOARD_POST_KIND, id)
        assertEquals(PostStatus.HIDDEN, post(id).status)
        open(BOARD_POST_KIND, id)
        open(BOARD_POST_KIND, id)
        assertEquals(PostStatus.PUBLISHED, post(id).status)
        assertEquals(listOf(PostStatus.HIDDEN, PostStatus.PUBLISHED), heard.filterIsInstance<PostStatusChanged>().map { it.to })
    }

    @Test
    fun `opening a target never brings back what an operator hid, what the author deleted, or a draft`() {
        val byOperator = h.newPost().id
        h.postService.moderate(moderator, "general", byOperator, PostStatus.HIDDEN, null)
        val reportedThenOperator = h.newPost().id
        hide(BOARD_POST_KIND, reportedThenOperator)
        h.postService.moderate(moderator, "general", reportedThenOperator, PostStatus.HIDDEN, null)
        val deleted = h.newPost().id
        hide(BOARD_POST_KIND, deleted)
        h.postService.delete(dev.sumin.skeleton.board.owner, "general", deleted)
        val draft = h.newPost(status = PostStatus.DRAFT).id
        hide(BOARD_POST_KIND, draft)

        listOf(byOperator, reportedThenOperator, deleted, draft).forEach { open(BOARD_POST_KIND, it) }

        assertEquals(PostStatus.HIDDEN, post(byOperator).status)
        assertEquals(PostStatus.HIDDEN, post(reportedThenOperator).status)
        assertEquals(PostStatus.DELETED, post(deleted).status)
        assertEquals(PostStatus.DRAFT, post(draft).status)
    }

    @Test
    fun `a reported comment leaves and rejoins the post's comment count`() {
        val post = h.newPost().id
        val id = h.commentService.create(other, "general", post, null, "text").comment.id
        hide(BOARD_COMMENT_KIND, id)
        assertEquals(CommentStatus.HIDDEN, comment(id).status)
        assertEquals(0, post(post).commentCount)
        open(BOARD_COMMENT_KIND, id)
        assertEquals(CommentStatus.PUBLISHED, comment(id).status)
        assertEquals(1, post(post).commentCount)
        assertEquals(listOf(CommentStatus.HIDDEN, CommentStatus.PUBLISHED), heard.filterIsInstance<CommentStatusChanged>().map { it.to })
    }

    @Test
    fun `a comment the post owner hid becomes the operators' once reports hide it, and is not reopened`() {
        val post = h.newPost().id
        val id = h.commentService.create(other, "general", post, null, "text").comment.id
        h.comments.setStatus(id, CommentStatus.HIDDEN, T0, ModeratedBy.OWNER)
        hide(BOARD_COMMENT_KIND, id)
        assertEquals(ModeratedBy.MODERATOR, comment(id).moderatedBy)
        open(BOARD_COMMENT_KIND, id)
        assertEquals(CommentStatus.HIDDEN, comment(id).status)
        assertEquals(0, heard.size)
    }

    @Test
    fun `other kinds and ids that are not numbers are ignored`() {
        val id = h.newPost().id
        hide("note", id)
        listOf("x", "0$id", "+$id", " $id").forEach { hide(BOARD_POST_KIND, it) }
        hide(BOARD_COMMENT_KIND, 999_999)
        assertEquals(PostStatus.PUBLISHED, post(id).status)
    }
}
