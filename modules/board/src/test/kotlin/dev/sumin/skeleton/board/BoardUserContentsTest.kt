package dev.sumin.skeleton.board

import dev.sumin.skeleton.common.author.AuthorIdentities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 신고 · 차단이 가리킬 수 있는 것 - 보는 사람에게 공개된 글 · 댓글만 */
class BoardUserContentsTest {
    private val h = ServiceHarness()

    private val present = AuthorIdentities { _, _, _ -> true }

    private fun contents(identities: AuthorIdentities? = null) = BoardUserContents(h.posts, h.comments, h.policy, BoardAuthorRules { identities })

    private fun insert(author: String, ref: String? = null, status: PostStatus = PostStatus.PUBLISHED) =
        h.posts.insert(NewPost("general", author, "title", "body", status, emptyList(), T0, authorRef = ref)).id

    @Test
    fun `a public post and comment give their owner, public author id and a copy of the text`() {
        val post = insert("acc_a", "prf_a")
        val comment = h.commentService.create(other, "general", post, null, "hello").comment.id
        val found = assertNotNull(contents(present).find("acc_viewer", BOARD_POST_KIND, "$post"))
        assertEquals("acc_a", found.ownerAccountId)
        assertEquals("prf_a", found.authorId)
        assertEquals("title\nbody", found.snapshot)
        assertEquals("hello", contents().find("acc_viewer", BOARD_COMMENT_KIND, "$comment")?.snapshot)
        assertEquals("acc_other", contents().find("acc_viewer", BOARD_COMMENT_KIND, "$comment")?.authorId)
    }

    @Test
    fun `what the viewer cannot see, is not public, or does not exist is not found - even for its author`() {
        val draft = insert("acc_a", status = PostStatus.DRAFT)
        val hidden = insert("acc_a")
        val comment = h.commentService.create(other, "general", hidden, null, "hello").comment.id
        h.posts.update(hidden, PostChange(status = PostStatus.HIDDEN), T0)
        val open = insert("acc_a")
        val gone = h.commentService.create(other, "general", open, null, "bye").comment.id
        h.comments.setStatus(gone, CommentStatus.DELETED, T0)

        listOf("$draft", "$hidden", "999999", "abc", "").forEach { assertNull(contents().find("acc_a", BOARD_POST_KIND, it), it) }
        listOf("$comment", "$gone", "abc").forEach { assertNull(contents().find("acc_a", BOARD_COMMENT_KIND, it), it) }
    }

    /** 신고 직후의 차단 - 가려진 그것을 신고한 사람만 찾는다. 보는 사람이 볼 수 없던 게시판의 것은 신고했어도 없는 것이다 */
    @Test
    fun `blocking also finds what reports hid, but only for those who reported that very item and could see it`() {
        val post = insert("acc_a")
        val comment = h.commentService.create(other, "general", post, null, "hello").comment.id
        h.comments.hideByReport(comment, T0)
        h.posts.hideByReport(post, T0)
        fun found(viewer: String, reported: Set<String>, policy: BoardPolicy = h.policy): List<Boolean> {
            val holds = object : BoardReportHolds {
                override fun held(kind: String, id: Long) = true
                override fun hiddenByReportOf(accountId: String, kind: String, id: Long) = accountId == "acc_reporter" && kind in reported
            }
            val source = BoardUserContents(h.posts, h.comments, policy, BoardAuthorRules { null }, holds)
            listOf(BOARD_POST_KIND to post, BOARD_COMMENT_KIND to comment).forEach { (kind, id) -> assertNull(source.find(viewer, kind, "$id"), "reporting") }
            return listOf(source.findToBlock(viewer, BOARD_POST_KIND, "$post") != null, source.findToBlock(viewer, BOARD_COMMENT_KIND, "$comment") != null)
        }
        val both = setOf(BOARD_POST_KIND, BOARD_COMMENT_KIND)
        assertEquals(listOf(true, true), found("acc_reporter", both))
        assertEquals(listOf(false, false), found("acc_viewer", both), "someone who did not report")
        assertEquals(listOf(true, false), found("acc_reporter", setOf(BOARD_POST_KIND)), "the comment was hidden by others")
        assertEquals(listOf(false, false), found("acc_reporter", setOf(BOARD_COMMENT_KIND)), "the post around it was hidden by others")
        val closed = object : BoardPolicy by h.policy { override fun canViewPost(caller: BoardCaller?, post: Post) = false }
        assertEquals(listOf(false, false), found("acc_reporter", both, closed))
    }

    /** 같은 글이 다른 글자의 id 로 신고되면 신고가 둘로 갈려, 가리거나 푸는 쪽이 어긋난다 */
    @Test
    fun `an id that is not the canonical number is not found`() {
        val post = insert("acc_a")
        val comment = h.commentService.create(other, "general", post, null, "hello").comment.id
        listOf("0%s", "+%s", " %s", "%s ", "-%s", "%s00000000000000000000").forEach {
            assertNull(contents().find("acc_viewer", BOARD_POST_KIND, it.format(post)), it)
            assertNull(contents().find("acc_viewer", BOARD_COMMENT_KIND, it.format(comment)), it)
        }
    }

    @Test
    fun `guests and erased accounts have no one to block, and an unclaimed row does not reveal its account id`() {
        listOf("guest:01J", "deleted:abc").forEach {
            val found = assertNotNull(contents().find("acc_viewer", BOARD_POST_KIND, "${insert(it)}"))
            assertNull(found.ownerAccountId)
            assertNull(found.authorId)
        }
        assertNull(assertNotNull(contents(present).find("acc_viewer", BOARD_POST_KIND, "${insert("acc_a")}")).authorId)
    }
}
