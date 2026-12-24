package dev.sumin.skeleton.moderation

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.TimeIdCursor
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.time.TimeProvider
import java.time.Instant
import java.util.Base64

/**
 * 신고를 받고, 문턱을 넘으면 자동으로 가리고, 운영자가 인정 · 기각 · 가리기 · 풀기를 한다.
 * 대상 상태 또는 미해결 신고가 바뀔 때마다 **같은 트랜잭션에서** [ModerationTasks.changed] 를 부른다(롤백되면 일도 없다).
 * 같은 대상의 동시 신고는 대상 행 잠금으로 한 줄로 선다. 운영자 동작은 같은 트랜잭션에서 [OperatorAuditLog] 에 남는다 - 사유 · 사본 원문은 싣지 않는다.
 */
class Moderation(
    private val store: ModerationStore,
    private val tasks: ModerationTasks,
    private val audit: OperatorAuditLog,
    private val time: TimeProvider,
    private val properties: ModerationProperties,
    private val listeners: () -> List<ModerationListener> = { emptyList() },
) {
    /**
     * 신고 하나. 같은 신고자의 두 번째는 무시한다([ReportOutcome.accepted] false). [counted] 가 false 면 문턱에 세지 않는다(예: 자기 글 신고).
     * [snapshot] 은 신고 순간의 글 사본 - 길면 자른다. 문턱은 열려 있는 대상에서만 자동 숨김을 일으킨다.
     */
    fun report(kind: String, id: String, reporterId: String, reason: String, counted: Boolean = true, snapshot: String? = null): ReportOutcome {
        validateTarget(kind, id)
        requireField("reporterId", reporterId.isNotBlank() && reporterId.length <= MAX_ID, "Size", "reporterId must be 1..$MAX_ID characters")
        val cleanReason = reason.trim()
        requireField("reason", cleanReason.isNotEmpty() && cleanReason.length <= MAX_REASON, "Size", "reason must be 1..$MAX_REASON characters")
        val text = snapshot?.take(properties.snapshotMaxLength)

        return store.transaction {
            val now = time.now()
            var target = store.lockTarget(kind, id, now)
            if (store.reportExists(kind, id, reporterId)) return@transaction ReportOutcome(false, target.status)
            val hadOpenReports = store.openReportExists(kind, id)
            val hadOpenCountedReports = counted && store.openReportExists(kind, id, countedOnly = true)
            if (!store.insertReport(kind, id, reporterId, cleanReason, counted, text, now)) return@transaction ReportOutcome(false, target.status)
            if (counted && target.status == ModerationStatus.OPEN && store.countCounted(kind, id, target.countSince) >= properties.autoHideThreshold) {
                target = target.copy(status = ModerationStatus.HIDDEN, hiddenBy = HiddenBy.AUTO, updatedAt = now, updatedBy = null)
                store.saveTarget(target)
                tasks.changed(kind, id)
                tell(target)
            } else if (!hadOpenReports || (counted && !hadOpenCountedReports)) {
                // 세는 신고의 첫 도착에도 낸다 - 세지 않는 신고가 먼저 열려 있어도 앱이 "세는 신고가 생겼다"를 알 수 있게
                tasks.changed(kind, id)
            }
            ReportOutcome(true, target.status)
        }
    }

    /** 앱이 부른다 - false 로 두면 운영자가 풀 수 없다(예: 작성자가 직접 지운 글). 바뀌면 일을 넣는다 */
    fun setRestorable(kind: String, id: String, restorable: Boolean) {
        validateTarget(kind, id)
        store.transaction {
            val now = time.now()
            val before = store.lockTarget(kind, id, now)
            if (before.restorable != restorable) {
                store.saveTarget(before.copy(restorable = restorable, updatedAt = now))
                tasks.changed(kind, id)
            }
        }
    }

    /** 신고를 인정한다 - 운영자가 가린 것으로 두고 열린 신고를 닫는다 */
    fun uphold(actor: String, kind: String, id: String): ModerationTarget = operate(actor, kind, id, "moderation.report.upheld") { before, now ->
        if (store.resolveOpen(kind, id, Resolution.UPHELD, actor, now) == 0) throw noOpenReports(kind, id)
        Change(before.copy(status = ModerationStatus.HIDDEN, hiddenBy = HiddenBy.OPERATOR), reportsClosed = true)
    }

    /** 신고를 기각한다 - 열린 신고를 닫고, 가려져 있고 되살릴 수 있으면 되살린다 */
    fun dismiss(actor: String, kind: String, id: String): ModerationTarget = operate(actor, kind, id, "moderation.report.dismissed") { before, now ->
        if (store.resolveOpen(kind, id, Resolution.DISMISSED, actor, now) == 0) throw noOpenReports(kind, id)
        // 운영자가 가린 것은 기각해도 그대로 - 자동으로 가려진 것만 되살리고, 옛 신고(인정된 것 포함)를 문턱에 다시 세지 않는다
        val revive = before.status == ModerationStatus.HIDDEN && before.hiddenBy == HiddenBy.AUTO && before.restorable
        Change(if (revive) before.copy(status = ModerationStatus.OPEN, hiddenBy = null, countSince = now) else before, reportsClosed = true)
    }

    /** 신고 없이 운영자가 직접 가린다 */
    fun hide(actor: String, kind: String, id: String): ModerationTarget = operate(actor, kind, id, "moderation.target.hidden") { before, _ ->
        Change(before.copy(status = ModerationStatus.HIDDEN, hiddenBy = HiddenBy.OPERATOR))
    }

    /** 푼다 - 되살릴 수 없으면 409. 열린 신고는 기각으로 닫고, 이 시각 이전 신고는 문턱에 다시 세지 않는다 */
    fun unhide(actor: String, kind: String, id: String): ModerationTarget = operate(actor, kind, id, "moderation.target.unhidden") { before, now ->
        if (!before.restorable) throw ApplicationException("Target $kind/$id cannot be restored", ModerationErrorCode.NOT_RESTORABLE)
        val closed = store.resolveOpen(kind, id, Resolution.DISMISSED, actor, now) > 0
        Change(before.copy(status = ModerationStatus.OPEN, hiddenBy = null, countSince = now), reportsClosed = closed)
    }

    /**
     * 대상 정리 - 그 대상의 상태 줄과 신고 줄을 지운다. 앱이 글을 영구 삭제할 때 같은 트랜잭션에서 부른다.
     * 일은 넣지 않는다(대상이 사라졌다) · 운영 HTTP 경로에는 내놓지 않는다.
     */
    fun forget(kind: String, id: String) {
        validateTarget(kind, id)
        store.transaction { store.forget(kind, id) }
    }

    fun find(kind: String, id: String): ModerationTarget? = store.find(kind, id)

    /** [accountId] 가 이 대상을 신고한 적이 있나(처리된 신고 포함). 잠금 읽기라 읽기 전용 트랜잭션 안에서 부르지 않는다(PostgreSQL 이 거절한다) */
    fun reportedBy(accountId: String, kind: String, id: String): Boolean = store.reportExists(kind, id, accountId)

    /** 열린 신고가 있는 대상, 최근 신고 순 */
    fun queue(kind: String? = null, cursor: String? = null, limit: Int? = null): QueuePage {
        val size = clamp(limit)
        val after = cursor?.let { decodeQueueCursor(it) }
        val rows = store.queue(kind, after, size + 1)
        val page = rows.take(size)
        val details = store.queueDetails(page)
        val items = page.map { row ->
            val (detail, target) = details.getValue(row.kind to row.id)
            QueueItem(
                row.kind, row.id, row.openReports, row.latest, detail.reasons, detail.latestSnapshot,
                target?.status ?: ModerationStatus.OPEN, target?.hiddenBy, target?.restorable ?: true,
            )
        }
        val next = if (rows.size > size) items.last().let { encode("${it.latestReportAt}|${it.targetKind}|${it.targetId}") } else null
        return QueuePage(items, next)
    }

    fun targets(status: ModerationStatus? = null, kind: String? = null, cursor: String? = null, limit: Int? = null): TargetPage {
        val size = clamp(limit)
        val after = cursor?.let { decode(it).split('|', limit = 2).takeIf { p -> p.size == 2 } ?: throw badCursor() }
        val rows = store.targets(status, kind, after?.get(0), after?.get(1), size + 1)
        val page = rows.take(size)
        val next = if (rows.size > size) page.last().let { encode("${it.kind}|${it.id}") } else null
        return TargetPage(page, next)
    }

    private fun operate(actor: String, kind: String, id: String, action: String, change: (ModerationTarget, Instant) -> Change): ModerationTarget {
        validateTarget(kind, id)
        return store.transaction {
            val now = time.now()
            val before = store.lockTarget(kind, id, now)
            val changed = change(before, now)
            val after = changed.target.copy(updatedAt = now, updatedBy = actor)
            store.saveTarget(after)
            if (after.status != before.status || after.hiddenBy != before.hiddenBy || changed.reportsClosed) tasks.changed(kind, id)
            tell(after)   // 상태가 같아도 알린다 - 그 사이 어긋난 쪽이 운영자의 결정에 다시 맞춘다
            audit.record(OperatorAction(actor, action, AUDIT_TARGET_TYPE, "$kind/$id", mapOf("kind" to kind)))
            after
        }
    }

    private fun tell(target: ModerationTarget) = listeners().forEach { it.changed(target) }

    /** [reportsClosed]: 열린 신고를 닫았다 - 상태가 안 바뀌어도 앱 효과(미해결 신고가 있으면 가림 등)를 다시 계산해야 한다 */
    private class Change(val target: ModerationTarget, val reportsClosed: Boolean = false)

    private fun noOpenReports(kind: String, id: String) = ApplicationException("No open reports for $kind/$id", PlatformErrorCode.NOT_FOUND)

    private fun validateTarget(kind: String, id: String) {
        requireField("kind", KIND.matches(kind), "Pattern", "kind must match ${KIND.pattern}")
        requireField("id", id.isNotBlank() && id.length <= MAX_ID, "Size", "id must be 1..$MAX_ID characters")
    }

    private fun clamp(limit: Int?) = (limit ?: properties.queue.defaultLimit).coerceIn(1, properties.queue.maxLimit)

    private fun requireField(field: String, ok: Boolean, code: String, message: String) {
        if (!ok) throw FieldValidationException(field, code, message)
    }

    private fun decodeQueueCursor(cursor: String): QueueCursor {
        val parts = decode(cursor).split('|', limit = 3)
        if (parts.size != 3) throw badCursor()
        val latest = runCatching { Instant.parse(parts[0]) }.getOrNull()?.takeIf(TimeIdCursor::storable) ?: throw badCursor()
        return QueueCursor(latest, parts[1], parts[2])
    }

    private fun badCursor() = FieldValidationException("cursor", "Invalid", "cursor is not valid")

    private fun encode(raw: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())

    private fun decode(cursor: String): String = runCatching { String(Base64.getUrlDecoder().decode(cursor)) }.getOrNull()?.takeIf { it.none(Char::isISOControl) } ?: throw badCursor()

    companion object {
        const val CHANGED_JOB_TYPE = "moderation.changed"
        const val AUDIT_TARGET_TYPE = "moderation-target"
        private const val MAX_ID = 128
        private const val MAX_REASON = 64
        private val KIND = Regex("[a-z0-9][a-z0-9._-]{0,63}")
    }
}

/** 앱이 목록을 그릴 때 부른다 - 가려진 id 만 돌려준다. 조건 조각(SQL)은 만들지 않는다: 읽은 목록의 id 를 한 번에 묻는다 */
class ModerationVisibility(private val store: ModerationStore) {
    fun hidden(kind: String, ids: Collection<String>): Set<String> = if (ids.isEmpty()) emptySet() else store.hiddenIds(kind, ids)

    fun isHidden(kind: String, id: String): Boolean = id in hidden(kind, listOf(id))
}
