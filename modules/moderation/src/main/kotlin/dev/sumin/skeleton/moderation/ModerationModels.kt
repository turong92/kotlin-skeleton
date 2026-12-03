package dev.sumin.skeleton.moderation

import java.time.Instant

enum class ModerationStatus { OPEN, HIDDEN }

/** 누가 가렸나 - 문턱을 넘어 자동으로(AUTO) 또는 운영자가(OPERATOR) */
enum class HiddenBy { AUTO, OPERATOR }

/** 신고를 닫은 결과 - 인정(숨김 유지) · 기각 */
enum class Resolution { UPHELD, DISMISSED }

/**
 * 신고 대상 하나의 상태 - 가렸나의 정본. [kind] 는 앱이 정하는 이름(`post` · `comment` …), [id] 는 앱 쪽 id.
 * [countSince] 이전에 들어온 신고는 문턱에 세지 않는다(운영자가 풀면 그 시각으로 옮겨진다).
 */
data class ModerationTarget(
    val kind: String,
    val id: String,
    val status: ModerationStatus,
    val hiddenBy: HiddenBy?,
    /** false 면 운영자가 풀 수 없다(앱이 정한다 - 예: 작성자가 직접 지운 글) */
    val restorable: Boolean,
    val countSince: Instant?,
    val updatedAt: Instant,
    val updatedBy: String?,
)

/** 신고 한 줄 - [snapshot] 은 신고 순간의 글 사본(처리하면 비운다) */
data class ModerationReport(
    val id: Long,
    val targetKind: String,
    val targetId: String,
    val reporterId: String,
    val reason: String,
    val counted: Boolean,
    val snapshot: String?,
    val resolution: Resolution?,
    val resolvedBy: String?,
    val resolvedAt: Instant?,
    val createdAt: Instant,
)

/** [accepted] 가 false 면 같은 신고자의 두 번째 신고라 무시됐다 */
data class ReportOutcome(val accepted: Boolean, val status: ModerationStatus)

/** 대기열 한 줄 - 열린 신고가 있는 대상 하나 */
data class QueueItem(
    val targetKind: String,
    val targetId: String,
    val openReports: Long,
    val latestReportAt: Instant,
    /** 사유별 열린 신고 수 */
    val reasons: Map<String, Long>,
    /** 가장 최근 신고가 남긴 글 사본 */
    val latestSnapshot: String?,
    val status: ModerationStatus,
    val hiddenBy: HiddenBy?,
    val restorable: Boolean,
)

data class QueuePage(val items: List<QueueItem>, val nextCursor: String?)

data class TargetPage(val items: List<ModerationTarget>, val nextCursor: String?)

/** 대기열 키셋 위치 - 정렬 (latest, kind, id) 내림차순에서 이 줄 다음부터 */
data class QueueCursor(val latest: Instant, val kind: String, val id: String)

/** 대기열 한 줄의 묶음 키(사유 · 사본은 [ModerationStore.queueDetails] 로 따로 읽는다) */
data class QueueRow(val kind: String, val id: String, val openReports: Long, val latest: Instant)

data class QueueDetail(val reasons: Map<String, Long>, val latestSnapshot: String?)
