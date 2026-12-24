package dev.sumin.skeleton.app.sample.board

import dev.sumin.skeleton.jobqueue.jdbc.Job
import dev.sumin.skeleton.jobqueue.jdbc.JobHandler
import dev.sumin.skeleton.moderation.Moderation
import org.springframework.stereotype.Component

/**
 * `moderation.changed` 잡을 받아 끝낸다. 하는 일은 없다 — 글 · 댓글의 숨김과 되살림은 board 가 신고 처리와 같은 트랜잭션에서 이미 맞췄다.
 * 그래도 처리기는 있어야 한다: 없으면 잡이 쌓이다가 유예(`skeleton.job-queue.unhandled-type-grace`) 뒤 DEAD 가 된다.
 * 운영자 알림 · 외부 색인 지우기처럼 글 상태 말고 더 할 일이 생기면 여기서 `Moderation.find` 로 현재 상태를 읽어 한다.
 */
@Component
class ModerationChangedJobHandler : JobHandler {
    override val type = Moderation.CHANGED_JOB_TYPE

    override fun handle(job: Job) = Unit
}
