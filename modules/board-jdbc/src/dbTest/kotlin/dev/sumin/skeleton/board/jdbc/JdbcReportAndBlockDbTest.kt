package dev.sumin.skeleton.board.jdbc

import dev.sumin.skeleton.board.BOARD_POST_KIND
import dev.sumin.skeleton.board.BoardAccess
import dev.sumin.skeleton.board.BoardErrorCode
import dev.sumin.skeleton.board.BoardException
import dev.sumin.skeleton.board.BoardReportHolds
import dev.sumin.skeleton.board.CommentStatus
import dev.sumin.skeleton.board.DefaultBoardPolicy
import dev.sumin.skeleton.board.ModeratedBy
import dev.sumin.skeleton.board.NewPost
import dev.sumin.skeleton.board.PostChange
import dev.sumin.skeleton.board.PostQuery
import dev.sumin.skeleton.board.PostSort
import dev.sumin.skeleton.board.PostStatus
import dev.sumin.skeleton.board.jdbc.BoardDb.T0
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun `the total with excluded authors counts the same rows as the page, with and without a search`() {
        val board = db.newBoard()
        val other = db.newBoard()
        fun post(author: String, ref: String?, title: String = "t", status: PostStatus = PostStatus.PUBLISHED, on: String = board) =
            db.posts.insert(NewPost(on, author, title, "b", status, emptyList(), T0, authorRef = ref))
        post("acc_keep", null)
        post("acc_keep", "prf_keep", title = "apple")
        // 공개 id 가 있는 글은 계정 id 가 목록에 있어도 남는다 — 공개 id 로만 가린다
        post("acc_blocked", "prf_other", title = "apple")
        post("acc_blocked", null, title = "apple")
        post("acc_x", "prf_blocked", title = "apple")
        // 아래 둘은 처음부터 세지 않는 글이라 전체 수에서 또 빠지면 안 된다
        post("acc_x", "prf_blocked", status = PostStatus.HIDDEN)
        post("acc_blocked", null, on = other)
        val query = PostQuery(board, 0, 20, PostSort.LATEST, excludedAuthors = setOf("acc_blocked", "prf_blocked"))

        val all = db.posts.page(query)
        assertEquals(3, all.values.size)
        assertEquals(3, all.totalElements)
        // 차단이 많으면 다른 쿼리로 센다 — 답은 같다
        assertEquals(3, db.posts.page(query.copy(excludedAuthors = query.excludedAuthors + List(100) { "prf_none_$it" })).totalElements)
        val searched = db.posts.page(query.copy(search = "apple"))
        assertEquals(2, searched.values.size)
        assertEquals(2, searched.totalElements)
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

    @Test
    fun `a draft its author publishes while the hiding report is still committing ends up hidden`() {
        db.jdbc.update("create table if not exists test_report_holds (id bigint primary key)", emptyMap<String, Any>())   // 신고 쪽 상태 표를 흉내 낸다
        val asked = CountDownLatch(1)
        val holds = BoardReportHolds { _, id -> (db.scalar("select count(*) from test_report_holds where id = :id", "id" to id) > 0).also { asked.countDown() } }
        val access = BoardAccess(db.boards, db.posts, db.comments, DefaultBoardPolicy(), holds = holds)
        val draft = db.newPost(db.newBoard(), status = PostStatus.DRAFT).id
        val reported = CountDownLatch(1)
        parallel(2) { i ->
            if (i == 0) {
                db.tx.executeWithoutResult {
                    db.jdbc.update("insert into test_report_holds (id) values (:id)", mapOf("id" to draft))
                    assertNull(db.posts.hideByReport(draft, T0), "a draft is not public, so there is nothing to hide yet")
                    reported.countDown()
                    assertTrue(asked.await(10, TimeUnit.SECONDS), "the publisher asked before this commits")   // 커밋 전의 답(신고 없음)을 이미 받아 갔다
                }
            } else {
                assertTrue(reported.await(10, TimeUnit.SECONDS))
                val refused = assertFailsWith<BoardException> {
                    access.publishing(BOARD_POST_KIND, draft, T0) {
                        db.posts.update(draft, PostChange(status = PostStatus.PUBLISHED, unlessModerated = true), T0)
                    }
                }
                assertEquals(BoardErrorCode.HIDDEN_BY_REPORTS, refused.errorCode)
            }
        }
        assertEquals(PostStatus.HIDDEN, db.posts.find(draft)!!.status)
    }
}
