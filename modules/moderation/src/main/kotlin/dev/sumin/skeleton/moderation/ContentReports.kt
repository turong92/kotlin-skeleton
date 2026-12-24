package dev.sumin.skeleton.moderation

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.content.UserContents
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.RateLimitStore

/**
 * 로그인한 사람이 보내는 신고. 대상이 있고 볼 수 있는지, 사본에 무엇을 담을지는 종류별 [dev.sumin.skeleton.common.content.UserContentSource] 가 답한다.
 * 결과를 돌려주지 않는다 — 두 번째 신고인지, 이미 가려졌는지, 몇 명이 신고했는지는 신고한 사람에게도 알리지 않는다.
 */
class ContentReports(
    private val moderation: Moderation,
    private val contents: UserContents,
    private val limits: RateLimitStore,
    private val time: TimeProvider,
    private val properties: ModerationProperties.Reports,
) {
    fun report(reporterId: String, kind: String, id: String, reason: String, note: String?) {
        // 대상을 찾기 전에 센다 — 없는 id 를 훑는 시도도 한도에 걸리게
        val limit = properties.rateLimit
        if (!limits.consume("moderation:report:$reporterId", limit.capacity, limit.window.toMillis(), time.now()).allowed) {
            throw ApplicationException("Too many reports", PlatformErrorCode.TOO_MANY_REQUESTS)
        }
        if (reason !in properties.reasons) throw FieldValidationException("reason", "Unknown", "reason must be one of ${properties.reasons}")
        val cleanNote = note?.trim()?.ifEmpty { null }
        if (cleanNote != null && cleanNote.length > MAX_NOTE) throw FieldValidationException("note", "Size", "note must be at most $MAX_NOTE characters")

        val content = contents.require(reporterId, kind, id)
        if (content.ownerAccountId == reporterId) throw ApplicationException("Own content cannot be reported", ModerationErrorCode.SELF_REPORT)
        // 메모는 사본 앞에 붙인다 — 신고가 처리되면 사본과 함께 비워진다
        val snapshot = listOfNotNull(cleanNote?.let { "[note] $it" }, content.snapshot).joinToString("\n\n").ifEmpty { null }
        moderation.report(kind, id, reporterId, reason, snapshot = snapshot)
    }

    private companion object {
        const val MAX_NOTE = 500
    }
}
