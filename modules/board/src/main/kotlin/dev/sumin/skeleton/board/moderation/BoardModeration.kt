package dev.sumin.skeleton.board.moderation

import dev.sumin.skeleton.board.BOARD_COMMENT_KIND
import dev.sumin.skeleton.board.BOARD_POST_KIND
import dev.sumin.skeleton.board.BoardActor
import dev.sumin.skeleton.board.BoardActorKind
import dev.sumin.skeleton.board.BoardAutoConfiguration
import dev.sumin.skeleton.board.BoardEvents
import dev.sumin.skeleton.board.BoardReportHolds
import dev.sumin.skeleton.board.BoardRevisionRepository
import dev.sumin.skeleton.board.CommentRepository
import dev.sumin.skeleton.board.CommentStatus
import dev.sumin.skeleton.board.CommentStatusChanged
import dev.sumin.skeleton.board.PostRepository
import dev.sumin.skeleton.board.PostStatus
import dev.sumin.skeleton.board.PostStatusChanged
import dev.sumin.skeleton.board.RevisionDecided
import dev.sumin.skeleton.board.RevisionOutcome
import dev.sumin.skeleton.board.RevisionTarget
import dev.sumin.skeleton.board.boardRowId
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.moderation.HiddenBy
import dev.sumin.skeleton.moderation.Moderation
import dev.sumin.skeleton.moderation.ModerationListener
import dev.sumin.skeleton.moderation.ModerationStatus
import dev.sumin.skeleton.moderation.ModerationTarget
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

/**
 * 신고 처리의 결과를 글 · 댓글의 공개 상태에 옮긴다 — 신고 쪽과 **같은 트랜잭션**이라 둘이 어긋나지 않는다. 멱등이다.
 * 되살리는 것은 신고 처리가 가린 것뿐이다: 운영자가 게시판에서 직접 가린 것과 글쓴이가 지운 것은 건드리지 않는다.
 */
class BoardModerationListener(
    private val posts: PostRepository,
    private val comments: CommentRepository,
    private val revisions: BoardRevisionRepository,
    private val events: BoardEvents,
    private val time: TimeProvider,
) : ModerationListener {
    override fun changed(target: ModerationTarget) {
        val id = boardRowId(target.id) ?: return
        val hide = target.status == ModerationStatus.HIDDEN
        val actor = BoardActor(BoardActorKind.MODERATOR, target.updatedBy)
        when (target.kind) {
            BOARD_POST_KIND -> post(id, hide, actor)
            BOARD_COMMENT_KIND -> comment(id, hide, actor)
        }
    }

    private fun post(id: Long, hide: Boolean, actor: BoardActor) {
        val hadRevision = hide && hasRevision(RevisionTarget.POST, id)
        val post = (if (hide) posts.hideByReport(id, time.now()) else posts.restoreFromReport(id, time.now())) ?: return
        events.publish(PostStatusChanged(post, if (hide) PostStatus.PUBLISHED else PostStatus.HIDDEN, post.status, actor))
        if (hadRevision) events.publish(RevisionDecided(RevisionTarget.POST, id, post.boardCode, id, RevisionOutcome.DISCARDED, actor))
    }

    private fun comment(id: Long, hide: Boolean, actor: BoardActor) {
        val hadRevision = hide && hasRevision(RevisionTarget.COMMENT, id)
        val comment = (if (hide) comments.hideByReport(id, time.now()) else comments.restoreFromReport(id, time.now())) ?: return
        val boardCode = posts.find(comment.postId)?.boardCode ?: return
        events.publish(CommentStatusChanged(comment, boardCode, if (hide) CommentStatus.PUBLISHED else CommentStatus.HIDDEN, comment.status, actor))
        if (hadRevision) events.publish(RevisionDecided(RevisionTarget.COMMENT, id, boardCode, comment.postId, RevisionOutcome.DISCARDED, actor))
    }

    private fun hasRevision(target: RevisionTarget, id: Long): Boolean = id in revisions.find(target, listOf(id))
}

/** `moderation` 이 클래스패스에 있으면 신고 숨김을 잇는다 — 신고가 꺼져 있으면 이 빈은 아무도 부르지 않는다 */
@AutoConfiguration(after = [BoardAutoConfiguration::class])
@ConditionalOnClass(ModerationListener::class)
class BoardModerationAutoConfiguration {
    /** 신고가 꺼져 있으면(`Moderation` 빈 없음) 아무것도 막지 않는다 — 끄고 나서도 게시판에서 풀 수 있어야 한다 */
    @Bean
    @ConditionalOnMissingBean
    fun boardReportHolds(moderation: ObjectProvider<Moderation>): BoardReportHolds =
        object : BoardReportHolds {
            override fun held(kind: String, id: Long) = moderation.getIfAvailable()?.find(kind, id.toString())?.status == ModerationStatus.HIDDEN

            override fun hiddenByReportOf(accountId: String, kind: String, id: Long): Boolean {
                val reports = moderation.getIfAvailable() ?: return false
                val target = reports.find(kind, id.toString()) ?: return false
                return target.status == ModerationStatus.HIDDEN && target.hiddenBy == HiddenBy.AUTO && reports.reportedBy(accountId, kind, id.toString())
            }
        }

    @Bean
    @ConditionalOnMissingBean
    fun boardModerationListener(
        posts: PostRepository, comments: CommentRepository, revisions: BoardRevisionRepository, events: BoardEvents, time: ObjectProvider<TimeProvider>,
    ): BoardModerationListener = BoardModerationListener(posts, comments, revisions, events, time.getIfAvailable { TimeProvider.systemUtc() })
}
