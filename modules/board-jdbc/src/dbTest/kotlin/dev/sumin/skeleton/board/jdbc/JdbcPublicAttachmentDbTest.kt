package dev.sumin.skeleton.board.jdbc

import dev.sumin.skeleton.board.BoardActor
import dev.sumin.skeleton.board.BoardActorKind
import dev.sumin.skeleton.board.BoardEvents
import dev.sumin.skeleton.board.BoardPublicAttachmentListener
import dev.sumin.skeleton.board.BoardPublicAttachments
import dev.sumin.skeleton.board.BoardPublicSyncAlerts
import dev.sumin.skeleton.board.CommentStatus
import dev.sumin.skeleton.board.CommentStatusChanged
import dev.sumin.skeleton.board.NewComment
import dev.sumin.skeleton.board.PostChange
import dev.sumin.skeleton.board.PostStatus
import dev.sumin.skeleton.board.Revision
import dev.sumin.skeleton.board.RevisionTarget
import dev.sumin.skeleton.board.jdbc.BoardDb.T0
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.upload.PublicUploads
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 공개 영역은 board 상태를 따라간다 - 공개된 것만 있고, 가리거나 지우거나 판으로 빠지면 사라진다. 사고 나는 쪽(공개 영역에 남음)을 본다 */
class JdbcPublicAttachmentDbTest {
    private val db = BoardDb
    private val repo = JdbcPublicAttachmentRepository(db.jdbc, db.tx, DbTestDatabase.dialect)
    private val revisions = JdbcBoardRevisionRepository(db.jdbc, db.tx, DbTestDatabase.dialect)

    /** 공개 영역을 흉내 낸다 - 객체는 비공개 키별로 하나 */
    private class FakeUploads : PublicUploads {
        val objects = mutableSetOf<String>()
        var failPublish: ((String) -> Unit)? = null
        var duringPublish: (() -> Unit)? = null
        var afterCopyTimeout = false
        val unpublishable = mutableSetOf<String>()
        override fun urlOf(privateKey: String) = "https://cdn/pub/$privateKey"
        override fun publicKeyOf(privateKey: String) = "pub/$privateKey"
        override fun publish(privateKey: String): Boolean {
            failPublish?.invoke(privateKey)
            if (privateKey in unpublishable) return false
            duringPublish?.invoke()
            objects += privateKey
            if (afterCopyTimeout) error("timeout after the copy went through")
            return true
        }
        var failUnpublish = false
        var purgeOn = false
        var purgeFails = false
        val purged = mutableListOf<String>()
        override fun purgeEnabled() = purgeOn
        override fun unpublish(privateKey: String) {   // 객체 삭제만 (동기)
            if (failUnpublish) error("S3 delete failed")
            duringUnpublish?.invoke(privateKey)
            objects -= privateKey
        }
        var duringUnpublish: ((String) -> Unit)? = null
        override fun purgePublicKey(publicKey: String) {
            if (purgeFails) error("CDN purge failed")
            purged += publicKey
        }
        /** 이미지 모듈이 있을 때처럼 한 비공개 키가 공개 객체를 여럿 만든다(썸네일 · WebP 사본) - 켜면 [publicKeysOf] 가 그것들을 말하고 [extras] 에 객체가 놓인다 */
        var legacy = emptySet<String>()   // 이미지 모듈을 켜기 전에 복사된(상태 줄 없는) 비공개 키
        override fun imagesOf(privateKeys: Collection<String>) = dev.sumin.skeleton.common.upload.PublicImages(unregistered = privateKeys.filter { it in legacy }.toSet())
        var withVariants = false
        val extras = mutableSetOf<String>()
        override fun publicKeysOf(privateKey: String) =
            if (withVariants) listOf("pub/$privateKey", "pub/$privateKey.thumb", "pub/$privateKey.alt.webp", "pub/$privateKey.thumb.alt.webp") else listOf("pub/$privateKey")
        override fun listPublicKeys() = objects.map { "pub/$it" } + extras
        override fun deletePublicKey(publicKey: String) { objects.removeIf { "pub/$it" == publicKey }; extras -= publicKey }
    }

    private val uploads = FakeUploads()
    private var now: Instant = T0

    init {
        db.jdbc.update("delete from board_public_attachment_runs", emptyMap<String, Any>())   // 같은 DB 를 쓰는 다른 시험의 「방금 돌았다」를 지운다
    }
    private val stuck = mutableListOf<String>()
    private val sync = BoardPublicAttachments(
        repo, { uploads }, TimeProvider { now }, null, Duration.ofHours(24),
        alerts = BoardPublicSyncAlerts { what, attempts, _ -> stuck += "$what#$attempts" }, alertAfterAttempts = 3,
        async = { it.run() },   // 시험은 곧바로 돌린다
    )

    /** 이 시험의 키 표지 - 같은 DB 의 다른 시험이 남긴 줄을 조정자가 함께 처리해도 이 시험의 단언은 자기 키만 본다 */
    private val tag = "t${System.nanoTime()}/"
    private fun mine(): Set<String> = uploads.objects.filter { it.startsWith(tag) }.map { it.removePrefix(tag) }.toSet()

    private fun comment(post: Long, status: CommentStatus, vararg keys: String) =
        db.comments.insert(NewComment(post, null, null, 0, "acc_a", "c", T0, status = status, attachments = keys.map { "$tag$it" }))!!

    @Test
    fun `a waiting comment's picture is not public, an approved one is, a hidden or deleted one is gone again`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PENDING, "a.png")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "waiting: private only")
        db.comments.setStatus(c.id, CommentStatus.PUBLISHED, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("a.png"), mine())
        db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "hidden: gone from the public area")
        db.comments.setStatus(c.id, CommentStatus.PUBLISHED, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        db.comments.setStatus(c.id, CommentStatus.DELETED, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "deleted: gone")
    }

    @Test
    fun `inside a caller's transaction the storage work waits until its connection is let go`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "tx.png")
        val later = mutableListOf<Runnable>()
        val attachments = BoardPublicAttachments(repo, { uploads }, TimeProvider { now }, async = { later += it })
        val events = BoardEvents { listOf(BoardPublicAttachmentListener(attachments)) }
        val hidden = CommentStatusChanged(c, "b", CommentStatus.PUBLISHED, CommentStatus.HIDDEN, BoardActor(BoardActorKind.MODERATOR))

        attachments.reconcile(RevisionTarget.COMMENT, c.id)
        later.clear()   // 위의 캐시 비우기
        db.tx.execute {
            db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0)
            events.publish(hidden)
        }
        assertEquals(setOf("tx.png"), mine(), "nothing is deleted while the finished transaction still holds its connection")
        later.toList().forEach(Runnable::run)
        assertEquals(emptySet(), mine())

        db.comments.setStatus(c.id, CommentStatus.PUBLISHED, T0)
        events.publish(hidden.copy(from = CommentStatus.HIDDEN, to = CommentStatus.PUBLISHED))
        assertEquals(setOf("tx.png"), mine(), "without a caller's transaction it is in step when the request ends")
    }

    @Test
    fun `an edit version's picture stays private until the edit is approved, and the dropped picture leaves`() {
        val board = db.newBoard()
        val post = db.newPost(board)
        val c = comment(post.id, CommentStatus.PUBLISHED, "old.png")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        revisions.submit(Revision(RevisionTarget.COMMENT, c.id, board, post.id, null, "new text", listOf("${tag}new.png"), T0, T0))
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        now = now.plus(Duration.ofDays(2))
        sync.fullPass()
        assertEquals(setOf("old.png"), mine(), "the version's picture is not public before approval - not even for the full pass")
        revisions.apply(RevisionTarget.COMMENT, c.id, T0.plusSeconds(1), revisions.find(RevisionTarget.COMMENT, listOf(c.id)).getValue(c.id).updatedAt)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("new.png"), mine())
    }

    @Test
    fun `hiding the post takes its comments' pictures down, and a row deleted behind our back is caught by the full pass`() {
        val post = db.newPost(db.newBoard(), attachments = listOf("${tag}post.png"))
        val c = comment(post.id, CommentStatus.PUBLISHED, "c.png")
        sync.reconcile(RevisionTarget.POST, post.id)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("post.png", "c.png"), mine())
        db.posts.update(post.id, PostChange(status = PostStatus.HIDDEN), T0)
        sync.reconcilePost(post.id)
        assertEquals(emptySet(), mine())

        val other = db.newPost(db.newBoard())
        val gone = comment(other.id, CommentStatus.PUBLISHED, "erased.png")
        sync.reconcile(RevisionTarget.COMMENT, gone.id)
        db.jdbc.update("delete from board_comment_attachments where comment_id = :id", mapOf("id" to gone.id))   // 탈퇴 삭제 등 표를 직접 지운 경우
        now = now.plus(Duration.ofDays(2))
        assertTrue(sync.fullPass() > 0)
        assertEquals(emptySet(), mine(), "the full pass removes what no row justifies any more")
    }

    @Test
    fun `a failed copy is retried from the queue, and a key held by two comments stays while one of them still shows it`() {
        val post = db.newPost(db.newBoard())
        val a = comment(post.id, CommentStatus.PUBLISHED, "shared.png")
        val b = comment(post.id, CommentStatus.PUBLISHED, "shared.png")
        uploads.failPublish = { error("S3 down") }
        sync.reconcile(RevisionTarget.COMMENT, a.id)
        assertEquals(emptySet(), mine())
        uploads.failPublish = null
        now = now.plus(Duration.ofMinutes(3))   // 늦춘 때(1분)와 임대(2분)가 지난 뒤
        assertTrue(sync.processQueue() >= 1, "the failed item was written down and is retried")
        assertEquals(setOf("shared.png"), mine())
        sync.reconcile(RevisionTarget.COMMENT, b.id)   // 둘 다 줄이 있다
        db.comments.setStatus(a.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, a.id)
        assertEquals(setOf("shared.png"), mine(), "the other comment still shows it")
        db.comments.setStatus(b.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, b.id)
        assertEquals(emptySet(), mine())
    }

    @Test
    fun `race A - hidden while the copy is going through - the copy is taken back at once`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "race.png")
        uploads.duringPublish = { db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0) }
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "eligibility is read again after the copy: a hide that landed in between is honoured")
        assertEquals(0L, db.scalar("select count(*) from board_public_attachments where target_id = :id", "id" to c.id))
    }

    @Test
    fun `race C - published again while the object is being deleted - the picture comes back at once`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "back.png")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0)
        // 되살린 쪽의 맞추기는 아직 남은 복사 줄을 보고 할 일이 없다고 여기고 끝난다
        uploads.duringUnpublish = {
            uploads.duringUnpublish = null
            db.comments.setStatus(c.id, CommentStatus.PUBLISHED, T0)
            sync.reconcile(RevisionTarget.COMMENT, c.id)
        }
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("back.png"), mine(), "eligibility is read again after the delete too - not broken until the full pass")
        assertEquals(1L, db.scalar("select count(*) from board_public_attachments where target_id = :id", "id" to c.id))
    }

    @Test
    fun `one transaction's events are worked through one after another - a picture two hidden comments share is gone`() {
        val post = db.newPost(db.newBoard())
        val two = List(2) { comment(post.id, CommentStatus.PUBLISHED, "both.png") }
        two.forEach { sync.reconcile(RevisionTarget.COMMENT, it.id) }
        val later = mutableListOf<Runnable>()
        val attachments = BoardPublicAttachments(repo, { uploads }, TimeProvider { now }, async = { later += it })
        val events = BoardEvents { listOf(BoardPublicAttachmentListener(attachments)) }
        db.tx.execute {
            two.forEach {
                db.comments.setStatus(it.id, CommentStatus.HIDDEN, T0)
                events.publish(CommentStatusChanged(it, "b", CommentStatus.PUBLISHED, CommentStatus.HIDDEN, BoardActor(BoardActorKind.MODERATOR)))
            }
        }
        // 나란히 돌면 서로 「다른 댓글이 아직 쥐고 있다」고 보고 둘 다 객체를 안 지운다
        assertEquals(1, later.size, "one piece of work for the whole transaction, not one thread per event")
        later.single().run()
        assertEquals(emptySet(), mine())
    }

    @Test
    fun `timeout B - the copy went through but the call timed out - hiding later still removes the object`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "timeout.png")
        uploads.afterCopyTimeout = true
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        uploads.afterCopyTimeout = false
        assertEquals(setOf("timeout.png"), mine(), "the object exists although the call failed")
        assertEquals(1L, db.scalar("select count(*) from board_public_attachments where target_id = :id", "id" to c.id), "the note stays - never 'unmark' on a timeout")
        db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "the stale object is gone, not left forever")
    }

    @Test
    fun `an object no row points to is deleted by the full pass, and one a row points to is kept`() {
        val post = db.newPost(db.newBoard())
        val kept = comment(post.id, CommentStatus.PUBLISHED, "kept.png")
        sync.reconcile(RevisionTarget.COMMENT, kept.id)
        uploads.objects += "${tag}orphan.png"   // 줄 없이 남은 객체 (겹침 · 시간 초과의 흔적)
        now = now.plus(Duration.ofDays(2))
        sync.fullPass()
        assertEquals(setOf("kept.png"), mine())
    }

    @Test
    fun `the full pass queues a copy made before the image module for a fresh publish, once the module has no status row for it`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "old.jpg")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("old.jpg"), mine())
        uploads.legacy = setOf("${tag}old.jpg")
        now = now.plus(Duration.ofDays(2))
        sync.fullPass()
        val queued = repo.claimQueued(1000, now.plus(Duration.ofHours(1)), Duration.ofMinutes(2))
        assertTrue(queued.any { it.target == RevisionTarget.COMMENT && it.id == c.id }, "the item is put back on the queue, where publish registers the image and re-copies the converted version")
    }

    @Test
    fun `the full pass never deletes the thumbnail or WebP copies a row points to, and still deletes an unreferenced one`() {
        uploads.withVariants = true
        val post = db.newPost(db.newBoard())
        val kept = comment(post.id, CommentStatus.PUBLISHED, "photo.jpg")
        sync.reconcile(RevisionTarget.COMMENT, kept.id)
        val pub = "pub/${tag}photo.jpg"
        uploads.extras += listOf("$pub.thumb", "$pub.alt.webp", "$pub.thumb.alt.webp")   // 복사가 만든 사본들
        uploads.extras += "pub/${tag}orphan.jpg.alt.webp"                                // 어느 줄도 가리키지 않는 사본
        now = now.plus(Duration.ofDays(2))
        sync.fullPass()
        assertEquals(setOf("$pub.thumb", "$pub.alt.webp", "$pub.thumb.alt.webp"), uploads.extras.filter { it.startsWith("pub/$tag") && !it.contains("orphan") }.toSet(), "every public object a row points to survives")
        assertFalse("pub/${tag}orphan.jpg.alt.webp" in uploads.extras, "the unreferenced copy is still cleaned")
        // 내려갈 때는 사본까지 함께
        db.comments.setStatus(kept.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, kept.id)
        assertEquals(emptySet(), mine())
    }

    @Test
    fun `the full pass runs once per interval on one instance, and a type that must not be public gets no copy`() {
        assertTrue(repo.tryStartRun("test-${System.nanoTime()}", T0, Duration.ofHours(24)), "first caller wins")
        val name = "test-${System.nanoTime()}"
        assertTrue(repo.tryStartRun(name, T0, Duration.ofHours(24)))
        assertFalse(repo.tryStartRun(name, T0.plusSeconds(60), Duration.ofHours(24)), "a second instance inside the interval does not run")
        assertTrue(repo.tryStartRun(name, T0.plus(Duration.ofHours(25)), Duration.ofHours(24)))

        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "notes.txt")
        uploads.unpublishable += "${tag}notes.txt"
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine())
        assertEquals(0L, db.scalar("select count(*) from board_public_attachments where target_id = :id", "id" to c.id), "nothing is noted for a copy that was never made")
    }

    // ---- 아웃박스: 쓰기와 같은 트랜잭션에서 큐에 적고, 리스너가 돌기 전에 죽어도 다음 조정이 맞춘다 ----

    private val queued = PublicQueueWriter(db.jdbc, DbTestDatabase.dialect) { true }
    private val comments = JdbcCommentRepository(db.jdbc, db.tx, DbTestDatabase.dialect, queued)
    private fun queueSize(target: RevisionTarget, id: Long) =
        db.scalar("select count(*) from board_public_attachment_queue where target_type = :t and target_id = :id", "t" to target.name, "id" to id)

    @Test
    fun `the process dies after the commit and before the listener - the next sweep still takes a hidden picture down`() {
        val post = db.newPost(db.newBoard())
        val c = comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}outbox.png")))!!
        assertEquals(1L, queueSize(RevisionTarget.COMMENT, c.id), "the insert wrote the queue line in its own transaction")
        sync.processQueue()   // 게시 - 리스너 없이 큐만으로 공개된다
        assertEquals(setOf("outbox.png"), mine())
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id))

        comments.setStatus(c.id, CommentStatus.HIDDEN, T0)   // 커밋됐고, 리스너(이벤트)는 돌지 않는다 = 프로세스가 죽었다
        assertEquals(setOf("outbox.png"), mine(), "still public: nobody reconciled yet")
        assertEquals(1L, queueSize(RevisionTarget.COMMENT, c.id))
        sync.processQueue()   // 다음 조정
        assertEquals(emptySet(), mine(), "the sweep takes it down within a minute")
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id))
    }

    @Test
    fun `hiding a post enqueues the post and its comments' pictures leave with the next sweep`() {
        val postRepo = JdbcPostRepository(db.jdbc, db.tx, DbTestDatabase.dialect, queued)
        val post = db.newPost(db.newBoard())
        val c = comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}under-post.png")))!!
        sync.processQueue()
        assertEquals(setOf("under-post.png"), mine())
        postRepo.update(post.id, PostChange(status = PostStatus.HIDDEN), T0)
        sync.processQueue()
        assertEquals(emptySet(), mine(), "the comment's picture leaves with its post - one queue line for the post is enough")
        assertEquals(0L, queueSize(RevisionTarget.POST, post.id))
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id))
    }

    @Test
    fun `the process dies while a hidden post's comments are being taken down - the post's line is still there and the next sweep finishes`() {
        val post = db.newPost(db.newBoard())
        repeat(2) { comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}dies-$it.png")))!! }
        sync.processQueue()
        assertEquals(setOf("dies-0.png", "dies-1.png"), mine())
        JdbcPostRepository(db.jdbc, db.tx, DbTestDatabase.dialect, queued).update(post.id, PostChange(status = PostStatus.HIDDEN), T0)
        var calls = 0
        uploads.duringUnpublish = { if (++calls == 2) throw InternalError("the process died") }
        assertFailsWith<InternalError> { sync.reconcilePost(post.id) }
        uploads.duringUnpublish = null
        assertEquals(1, mine().size, "one is down, the other was not reached")
        assertEquals(1L, queueSize(RevisionTarget.POST, post.id), "the comments have no line of their own - the post's line is the only note of what is left")
        sync.processQueue()
        assertEquals(emptySet(), mine())
        assertEquals(0L, queueSize(RevisionTarget.POST, post.id))
    }

    @Test
    fun `a hidden post whose comment's picture cannot be deleted is retried at most five minutes apart too`() {
        val post = db.newPost(db.newBoard())
        comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}stuck-under-post.png")))!!
        sync.processQueue()
        JdbcPostRepository(db.jdbc, db.tx, DbTestDatabase.dialect, queued).update(post.id, PostChange(status = PostStatus.HIDDEN), now)
        uploads.failUnpublish = true
        sync.reconcilePost(post.id)
        repeat(9) { now = now.plus(Duration.ofMinutes(6)); sync.processQueue() }
        assertEquals(10L, db.scalar("select coalesce(max(attempts), 0) from board_public_attachment_queue where target_type = 'POST' and target_id = :id", "id" to post.id))
        uploads.failUnpublish = false
        now = now.plus(Duration.ofMinutes(6)); sync.processQueue()
        assertEquals(emptySet(), mine())
    }

    @Test
    fun `with the public area off nothing is written to the queue`() {
        val off = JdbcCommentRepository(db.jdbc, db.tx, DbTestDatabase.dialect, PublicQueueWriter(db.jdbc, DbTestDatabase.dialect) { false })
        val post = db.newPost(db.newBoard())
        val c = off.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}off.png")))!!
        off.setStatus(c.id, CommentStatus.HIDDEN, T0)
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id), "default settings: no extra write queries, no queue rows")
    }

    @Test
    fun `approving an edit version queues the target in the same transaction`() {
        val board = db.newBoard()
        val post = db.newPost(board)
        val c = comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}before.png")))!!
        sync.processQueue()
        val revs = JdbcBoardRevisionRepository(db.jdbc, db.tx, DbTestDatabase.dialect, queued)
        revs.submit(Revision(RevisionTarget.COMMENT, c.id, board, post.id, null, "new", listOf("${tag}after.png"), T0, T0))
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id), "submitting changes nothing public")
        revs.apply(RevisionTarget.COMMENT, c.id, T0.plusSeconds(1), revs.find(RevisionTarget.COMMENT, listOf(c.id)).getValue(c.id).updatedAt)
        assertEquals(1L, queueSize(RevisionTarget.COMMENT, c.id))
        sync.processQueue()
        assertEquals(setOf("after.png"), mine())
    }

    @Test
    fun `a post hidden and published again gets its comments' pictures back - not a day later`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "again.png")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("again.png"), mine())
        db.posts.update(post.id, PostChange(status = PostStatus.HIDDEN), T0)
        sync.reconcilePost(post.id)
        assertEquals(emptySet(), mine())
        assertEquals(0L, db.scalar("select count(*) from board_public_attachments where target_id = :id", "id" to c.id), "no copy row is left for the comment")
        db.posts.update(post.id, PostChange(status = PostStatus.PUBLISHED), T0)
        sync.reconcilePost(post.id)
        assertEquals(setOf("again.png"), mine(), "back at once: the comment had no copy any more, and it is still found by its attachments")
    }

    @Test
    fun `a write that lands while we reconcile keeps its queue line - the line goes only if its number is still the one we read`() {
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "race-queue.png")
        repo.enqueue(RevisionTarget.COMMENT, c.id, T0)
        val read = repo.queueVersion(RevisionTarget.COMMENT, c.id)!!
        repo.enqueue(RevisionTarget.COMMENT, c.id, T0)   // 읽은 뒤 또 쓰기 - 줄은 하나고 번호만 오른다
        assertEquals(1L, queueSize(RevisionTarget.COMMENT, c.id))
        assertTrue(repo.queueVersion(RevisionTarget.COMMENT, c.id)!! > read)
        repo.dequeue(RevisionTarget.COMMENT, c.id, read)
        assertEquals(1L, queueSize(RevisionTarget.COMMENT, c.id), "the newer write is not lost")
        fun claimed() = repo.claimQueued(1000, T0.plusSeconds(1), Duration.ofMinutes(2)).any { it.target == RevisionTarget.COMMENT && it.id == c.id }
        assertTrue(claimed())
        assertFalse(claimed(), "leased to the sweep that took it")
        repo.enqueue(RevisionTarget.COMMENT, c.id, T0)
        assertTrue(claimed(), "a newer write does not wait for that lease")
        repo.dequeue(RevisionTarget.COMMENT, c.id, repo.queueVersion(RevisionTarget.COMMENT, c.id)!!)
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id))
    }

    @Test
    fun `a hide that is written while the listener is copying is still taken care of by the next sweep`() {
        val post = db.newPost(db.newBoard())
        val c = comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}during.png")))!!
        // 리스너(reconcile)가 복사하는 동안 다른 요청이 가린다 - 줄이 다시 적힌다
        uploads.duringPublish = { comments.setStatus(c.id, CommentStatus.HIDDEN, T0); uploads.duringPublish = null }
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "taken back by the re-read after the copy")
        assertEquals(1L, queueSize(RevisionTarget.COMMENT, c.id), "and the line of the write that landed meanwhile stays for the sweep")
        sync.processQueue()
        assertEquals(0L, queueSize(RevisionTarget.COMMENT, c.id))
    }

    private fun purgeQueueSize() = db.scalar("select count(*) from board_public_purge_queue")

    @Test
    fun `the object is deleted first and the CDN purge runs after, off the request - a hide leaves a purge line that the async kick takes`() {
        uploads.purgeOn = true
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "purge.png")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(emptySet(), mine(), "the object is gone first")
        assertTrue(uploads.purged.contains("pub/${tag}purge.png"), "and the cache purge ran for its public key")
        assertEquals(0L, db.scalar("select count(*) from board_public_purge_queue where public_key = :k", "k" to "pub/${tag}purge.png"))
    }

    @Test
    fun `a failing purge keeps the object gone, backs off exponentially, alerts after N attempts and goes through once the CDN is back`() {
        uploads.purgeOn = true
        uploads.purgeFails = true
        val post = db.newPost(db.newBoard())
        val c = comment(post.id, CommentStatus.PUBLISHED, "slow-purge.png")
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        db.comments.setStatus(c.id, CommentStatus.HIDDEN, T0)
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        val key = "pub/${tag}slow-purge.png"
        assertEquals(emptySet(), mine(), "purge trouble never un-deletes the object")
        fun attempts() = db.scalar("select attempts from board_public_purge_queue where public_key = :k", "k" to key)
        assertEquals(1L, attempts())
        sync.processPurges()   // 같은 시각: 아직 늦춘 때가 아니다
        assertEquals(1L, attempts(), "backed off: no retry before its time")
        now = now.plus(Duration.ofMinutes(3)); sync.processPurges()
        assertEquals(2L, attempts())
        now = now.plus(Duration.ofMinutes(10)); sync.processPurges()
        assertEquals(3L, attempts())
        assertTrue(stuck.any { it == "purge:$key#3" }, "the owner is told once it has failed 3 times: $stuck")
        uploads.purgeFails = false
        now = now.plus(Duration.ofHours(2)); sync.processPurges()
        assertTrue(uploads.purged.contains(key))
        assertEquals(0L, db.scalar("select count(*) from board_public_purge_queue where public_key = :k", "k" to key))
    }

    @Test
    fun `a reconcile that keeps failing counts its attempts, spaces them out and alerts - and a new write starts over`() {
        val post = db.newPost(db.newBoard())
        val c = comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}stuck.png")))!!
        uploads.failPublish = { error("S3 down") }
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        fun attempts() = db.scalar("select attempts from board_public_attachment_queue where target_type = 'COMMENT' and target_id = :id", "id" to c.id)
        assertEquals(1L, attempts())
        assertEquals(0, sync.processQueue().let { sync.processQueue() }, "still backed off")
        now = now.plus(Duration.ofMinutes(3)); sync.processQueue()
        now = now.plus(Duration.ofMinutes(10)); sync.processQueue()
        assertEquals(3L, attempts())
        assertTrue(stuck.any { it == "comment:${c.id}#3" }, "alert at the 3rd failure: $stuck")
        uploads.failPublish = null
        comments.setStatus(c.id, CommentStatus.PUBLISHED, now)   // 새 쓰기 - 횟수가 0 으로 돌아가고 곧바로 다시 시도된다
        assertEquals(0L, attempts())
        now = now.plus(Duration.ofMinutes(3))
        sync.processQueue()
        assertEquals(setOf("stuck.png"), mine())
    }


    @Test
    fun `an item that still has something to take down is retried at most five minutes apart - not an hour`() {
        val post = db.newPost(db.newBoard())
        val c = comments.insert(NewComment(post.id, null, null, 0, "acc_a", "c", T0, attachments = listOf("${tag}stuck-delete.png")))!!
        sync.reconcile(RevisionTarget.COMMENT, c.id)
        assertEquals(setOf("stuck-delete.png"), mine())
        uploads.failUnpublish = true
        comments.setStatus(c.id, CommentStatus.HIDDEN, now)
        sync.reconcile(RevisionTarget.COMMENT, c.id)   // 지우기가 실패했다
        fun attempts() = db.scalar("select attempts from board_public_attachment_queue where target_type = 'COMMENT' and target_id = :id", "id" to c.id)
        assertEquals(1L, attempts())
        // 열 번 연달아 실패해도 6분마다 다시 시도된다 - 상한이 없으면 4번째부터 8분 · 16분 … 으로 벌어져 6분 뒤엔 시도되지 않는다
        repeat(9) { now = now.plus(Duration.ofMinutes(6)); sync.processQueue() }
        assertEquals(10L, attempts(), "retried every time the five-minute cap allowed")
        assertEquals(setOf("stuck-delete.png"), mine())
        uploads.failUnpublish = false
        now = now.plus(Duration.ofMinutes(6)); sync.processQueue()
        assertEquals(emptySet(), mine(), "taken down as soon as the storage works again")
    }
}
