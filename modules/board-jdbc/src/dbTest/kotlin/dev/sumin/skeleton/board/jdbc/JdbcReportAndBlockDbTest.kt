package dev.sumin.skeleton.board.jdbc

import dev.sumin.skeleton.board.CommentStatus
import dev.sumin.skeleton.board.ModeratedBy
import dev.sumin.skeleton.board.NewPost
import dev.sumin.skeleton.board.PostChange
import dev.sumin.skeleton.board.PostQuery
import dev.sumin.skeleton.board.PostSort
import dev.sumin.skeleton.board.PostStatus
import dev.sumin.skeleton.board.jdbc.BoardDb.T0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 차단한 작성자를 뺀 쪽 나눔, 신고 처리의 조건부 가리기 · 되살리기 */
class JdbcReportAndBlockDbTest {
    private val db = BoardDb

    @Test
    fun `excluded authors are gone from both the page and the total, matched by public id or by account id on old rows`() {
        val board = db.newBoard()
        repeat(3) { db.newPost(board, author = "acc_keep") }
        repeat(2) { db.newPost(board, author = "acc_old") }
        repeat(2) { db.posts.insert(NewPost(board, "acc_new", "t", "b", PostStatus.PUBLISHED, emptyList(), T0, authorRef = "prf_blocked")) }
        val query = PostQuery(board, 0, 2, PostSort.LATEST, excludedAuthors = setOf("acc_old", "prf_blocked"))

        val first = db.posts.page(query)
        assertEquals(3, first.totalElements)
        assertEquals(2, first.values.size)
        assertEquals(1, db.posts.page(query.copy(page = 1)).values.size)
        assertEquals(7, db.posts.page(query.copy(excludedAuthors = emptySet())).totalElements)
    }

    @Test
    fun `reports hide a public post and restore only what they hid`() {
        val board = db.newBoard()
        val reported = db.newPost(board).id
        assertEquals(PostStatus.HIDDEN, assertNotNull(db.posts.hideByReport(reported, T0)).status)
        assertNull(db.posts.hideByReport(reported, T0))
        assertEquals(PostStatus.PUBLISHED, assertNotNull(db.posts.restoreFromReport(reported, T0)).status)

        val byOperator = db.newPost(board).id
        db.posts.update(byOperator, PostChange(status = PostStatus.HIDDEN, moderatedBy = ModeratedBy.MODERATOR), T0)
        val deleted = db.newPost(board).id
        db.posts.hideByReport(deleted, T0)
        db.posts.update(deleted, PostChange(status = PostStatus.DELETED), T0)
        listOf(byOperator, deleted).forEach { assertNull(db.posts.restoreFromReport(it, T0)) }
        assertEquals(PostStatus.HIDDEN, db.posts.find(byOperator)!!.status)
        assertEquals(PostStatus.DELETED, db.posts.find(deleted)!!.status)
    }

    @Test
    fun `reports hide and restore a comment with its post's count, and take over one the post owner hid`() {
        val post = db.newPost(db.newBoard()).id
        val reported = db.comment(db.comments, post).id
        assertEquals(CommentStatus.HIDDEN, assertNotNull(db.comments.hideByReport(reported, T0)).status)
        assertEquals(0, db.posts.find(post)!!.commentCount)
        assertEquals(CommentStatus.PUBLISHED, assertNotNull(db.comments.restoreFromReport(reported, T0)).status)
        assertEquals(1, db.posts.find(post)!!.commentCount)

        val byOwner = db.comment(db.comments, post).id
        db.comments.setStatus(byOwner, CommentStatus.HIDDEN, T0, ModeratedBy.OWNER)
        assertNull(db.comments.hideByReport(byOwner, T0))
        assertEquals(ModeratedBy.MODERATOR, db.comments.find(byOwner)!!.moderatedBy)
        assertNull(db.comments.restoreFromReport(byOwner, T0))
    }

    @Test
    fun `an author or a post owner cannot write over a decision that was made meanwhile`() {
        val post = db.newPost(db.newBoard()).id
        val publish = PostChange(status = PostStatus.PUBLISHED, unlessModerated = true)
        assertNotNull(db.posts.update(post, publish, T0))
        listOf(PostStatus.HIDDEN, PostStatus.DELETED).forEach {
            db.posts.update(post, PostChange(status = it, moderatedBy = ModeratedBy.MODERATOR), T0)
            assertNull(db.posts.update(post, publish, T0))
            assertEquals(it, db.posts.find(post)!!.status)
        }

        val open = db.newPost(db.newBoard()).id
        val comment = db.comment(db.comments, open).id
        db.comments.setStatus(comment, CommentStatus.HIDDEN, T0, ModeratedBy.OWNER)
        assertNotNull(db.comments.setStatus(comment, CommentStatus.PUBLISHED, T0, ModeratedBy.OWNER))
        db.comments.setStatus(comment, CommentStatus.HIDDEN, T0, ModeratedBy.MODERATOR)
        assertNull(db.comments.setStatus(comment, CommentStatus.PUBLISHED, T0, ModeratedBy.OWNER))
        assertEquals(CommentStatus.HIDDEN, db.comments.find(comment)!!.status)
    }

    @Test
    fun `whichever comes first, a post hidden by reports stays hidden while its author saves it as public`() {
        val board = db.newBoard()
        repeat(10) {
            val post = db.newPost(board).id
            parallel(8) { i ->
                if (i == 0) db.posts.hideByReport(post, T0) else db.posts.update(post, PostChange(status = PostStatus.PUBLISHED, unlessModerated = true), T0)
            }
            assertEquals(PostStatus.HIDDEN, db.posts.find(post)!!.status)
        }
    }
}
