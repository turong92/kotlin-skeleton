package dev.sumin.skeleton.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 차단한 사람의 글 · 댓글은 차단한 사람에게만 안 보인다 */
class BoardBlocksTest {
    private val blocked = BoardCaller("acc_blocked")
    private val third = BoardCaller("acc_third")
    private val notices = mutableListOf<BoardCommentNotice>()

    /** acc_other 가 acc_blocked 를 차단했다. 운영자도 같은 사람을 차단해 두었다 */
    private val h = ServiceHarness(
        notifier = BoardNotifier { notices += it },
        blocks = BoardBlocks { if (it == other.accountId || it == moderator.accountId) setOf(blocked.accountId) else emptySet() },
    )

    private fun list(caller: BoardCaller?, page: Int = 0, size: Int = 20, mine: Boolean = false) =
        h.postService.list(caller, "general", PostListRequest(page, size, mine = mine))

    private fun comment(caller: BoardCaller, post: Long, parent: Long? = null) =
        h.commentService.create(caller, "general", post, parent, "text").comment

    private fun comments(caller: BoardCaller?, post: Long) = h.commentService.list(caller, "general", post, 0, 20, CommentSort.OLDEST)

    @Test
    fun `a blocked author's posts leave the list before paging, so pages stay full and the total matches`() {
        repeat(3) { h.newPost(owner); h.newPost(blocked) }

        val first = list(other, size = 2)
        assertEquals(3, first.totalElements)
        assertEquals(2, first.values.size)
        assertEquals(1, list(other, page = 1, size = 2).values.size)
        listOf(null, third, blocked, moderator).forEach { assertEquals(6, list(it).totalElements, "caller $it") }
        assertEquals(3, list(blocked, mine = true).totalElements)
    }

    @Test
    fun `a blocked author's post is not found for the blocker, and only for the blocker`() {
        val post = h.newPost(blocked).id

        assertEquals(BoardErrorCode.POST_NOT_FOUND, h.failure { h.postService.get(other, "general", post) })
        assertEquals(BoardErrorCode.POST_NOT_FOUND, h.failure { comments(other, post) })
        assertEquals(BoardErrorCode.POST_NOT_FOUND, h.failure { comment(other, post) })
        assertEquals(BoardErrorCode.POST_NOT_FOUND, h.failure { h.reactionService.reactToPost(other, "general", post, "LIKE") })
        listOf(null, third, blocked, moderator).forEach { assertEquals(post, h.postService.get(it, "general", post).post.id) }
    }

    @Test
    fun `a blocked author's comment keeps its place but shows nothing, and takes no reply or reaction from the blocker`() {
        val post = h.newPost(owner).id
        val root = comment(blocked, post)
        val reply = comment(third, post, root.id)

        val seen = comments(other, post).values.single()
        assertNull(seen.body)
        assertNull(seen.author)
        assertEquals(1, seen.replyCount)
        assertEquals(reply.id, seen.replies.single().comment.id)
        assertNotNull(seen.replies.single().body)
        listOf(null, third, blocked, moderator).forEach { assertNotNull(comments(it, post).values.single().body, "caller $it") }

        assertEquals(BoardErrorCode.POST_NOT_COMMENTABLE, h.failure { comment(other, post, root.id) })
        h.failure { h.reactionService.reactToComment(other, "general", post, root.id, "LIKE") }
        h.reactionService.reactToComment(third, "general", post, root.id, "LIKE")
    }

    @Test
    fun `the blocker is not notified of the blocked author's comments`() {
        val post = h.newPost(other).id
        comment(blocked, post)
        assertEquals(emptyList(), notices.map { it.recipientId })

        comment(third, post)
        assertEquals(listOf(other.accountId), notices.map { it.recipientId })

        // 차단하기 전에 그 사람의 글에 달아 둔 댓글 — 답글 알림을 눌러도 글이 404 라 보내지 않는다
        notices.clear()
        val blockedPost = h.newPost(blocked).id
        val mine = h.comments.insert(NewComment(blockedPost, null, null, 0, other.accountId, "before the block", T0))!!
        comment(third, blockedPost, mine.id)
        assertEquals(emptyList(), notices.map { it.recipientId })
    }
}
