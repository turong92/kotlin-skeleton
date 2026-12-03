package dev.sumin.skeleton.moderation.jdbc

import dev.sumin.skeleton.jobqueue.jdbc.JobQueue
import dev.sumin.skeleton.json.JsonCodec
import dev.sumin.skeleton.moderation.Moderation
import dev.sumin.skeleton.moderation.ModerationTasks

/** `moderation.changed` 일의 본문 - id 만 싣는다. 처리하는 쪽(앱)이 현재 상태를 `moderation_targets` 에서 다시 읽는다 */
data class ModerationChanged(val targetKind: String, val targetId: String)

/** 호출자의 트랜잭션에 합류해 일을 넣는다 - 롤백되면 일도 없다. 처리기는 앱이 `JobHandler` 로 두는 것이고 이 모듈엔 없다 */
class JdbcModerationTasks(private val queue: JobQueue, private val json: JsonCodec) : ModerationTasks {
    override fun changed(kind: String, id: String) {
        queue.enqueue(Moderation.CHANGED_JOB_TYPE, json.stringify(json.toDocument(ModerationChanged(kind, id))))
    }
}
