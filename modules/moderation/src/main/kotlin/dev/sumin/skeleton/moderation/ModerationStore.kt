package dev.sumin.skeleton.moderation

import java.time.Instant

/** 저장 포트 - 구현은 `moderation-jdbc`. [transaction] 안에서 부른 것은 한 트랜잭션이다(바깥 트랜잭션이 있으면 합류) */
interface ModerationStore {
    fun <T> transaction(block: () -> T): T

    /** 대상 행을 없으면 OPEN 으로 만들고 `FOR UPDATE` 로 잠가 읽는다 - 같은 대상의 동시 신고를 한 줄로 세운다. [transaction] 안에서만 */
    fun lockTarget(kind: String, id: String, now: Instant): ModerationTarget

    fun saveTarget(target: ModerationTarget)

    fun find(kind: String, id: String): ModerationTarget?

    /** 잠금 읽기다 - 바깥 트랜잭션의 옛 스냅숏이 아니라 커밋된 최신을 본다 */
    fun reportExists(kind: String, id: String, reporterId: String): Boolean

    /** 열린(미해결) 신고가 하나라도 있나 - 잠금 읽기. [countedOnly] 면 문턱에 세는 신고만 본다 */
    fun openReportExists(kind: String, id: String, countedOnly: Boolean = false): Boolean

    /** 신고 줄을 넣는다. 같은 신고자의 중복 키면 false */
    fun insertReport(kind: String, id: String, reporterId: String, reason: String, counted: Boolean, snapshot: String?, now: Instant): Boolean

    /** 대상 상태 줄과 신고 줄을 지운다 */
    fun forget(kind: String, id: String)

    /**
     * 이 계정이 낸 신고의 신고자를 [tombstone] 으로 바꾸고 사본에서 그 사람의 메모를 뺀다([ReportSnapshots.withoutNote]). 줄은 남아 신고 수 · 문턱 셈이 그대로다.
     * 두 번 불러도 같다 — 지운 뒤 아직 살아 있던 토큰으로 같은 대상을 또 신고한 줄이 있으면 그 줄은 버린다(신고자당 한 번).
     */
    fun anonymizeReporter(accountId: String, tombstone: String)

    /** 문턱에 셀 신고 수(잠금 읽기) - 세는 신고이고, 기각되지 않았고, [since] 보다 나중인 것 */
    fun countCounted(kind: String, id: String, since: Instant?): Long

    /** 열린 신고를 닫고 글 사본을 비운다. 닫은 줄 수를 돌려준다 */
    fun resolveOpen(kind: String, id: String, resolution: Resolution, by: String, now: Instant): Int

    /** 열린 신고가 있는 대상, 최근 신고 순(키셋). [kind] 가 null 이면 전부 */
    fun queue(kind: String?, after: QueueCursor?, limit: Int): List<QueueRow>

    /** 한 페이지 대상들의 사유별 수 · 최근 사본 · 상태를 묶음으로 읽는다(대상마다 따로 읽지 않는다) */
    fun queueDetails(rows: List<QueueRow>): Map<Pair<String, String>, Pair<QueueDetail, ModerationTarget?>>

    fun hiddenIds(kind: String, ids: Collection<String>): Set<String>

    /** 대상 목록(운영자 화면) - (kind, id) 오름차순 키셋 */
    fun targets(status: ModerationStatus?, kind: String?, afterKind: String?, afterId: String?, limit: Int): List<ModerationTarget>
}

/** 상태가 바뀌었다는 일을 큐에 넣는다 - 구현은 호출자 트랜잭션에 합류한다. 본문엔 id 만 싣는다(처리는 앱이 현재 상태를 읽어 한다) */
fun interface ModerationTasks {
    fun changed(kind: String, id: String)
}
