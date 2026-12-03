package dev.sumin.skeleton.screening

import java.time.Instant
import java.time.LocalDate

/** 사전 한 줄 - [normalized] 가 사전에 들어가는 꼴이고 (종류, 다듬은 꼴)이 키다. [term] 은 운영자가 쓴 원문 */
data class ScreeningTerm(val kind: String, val normalized: String, val term: String)

/** 하루 · 종류 · 말 하나의 횟수 ([term] 이 빈 문자열이면 종류 전체 횟수) */
data class StatRow(val day: LocalDate, val kind: String, val term: String, val count: Int)

/** 거절 기록 한 줄 - 어디에서(ref) 어떤 사전어에 걸렸나. 사용자가 쓴 글 자체는 담지 않는다 */
data class RejectionRow(val id: Long, val ref: String?, val terms: String, val createdAt: Instant)

/** 목록의 키셋 위치 - 이 줄보다 오래된(같은 시각이면 id 가 작은) 줄부터 */
data class RejectionCursor(val createdAt: Instant, val id: Long)

/** 거절 기록 한 쪽 - [nextCursor] 가 있으면 다음 쪽이 있다 */
data class RejectionPage(val rows: List<RejectionRow>, val nextCursor: String?)

/** 저장 포트. 구현은 `screening-jdbc` (앱이 갈아 끼울 수도 있다) */
interface ScreeningStore {
    fun <T> transaction(block: () -> T): T

    fun terms(kind: String? = null): List<ScreeningTerm>

    /** 이미 있으면 false (같은 말을 두 번 더해도 한 줄) */
    fun addTerm(term: ScreeningTerm): Boolean

    fun removeTerm(kind: String, normalized: String): Boolean

    /** (day, kind, term) 의 횟수를 하나 올린다 - 동시에 불러도 잃지 않는다 */
    fun count(day: LocalDate, kind: String, term: String)

    fun stats(from: LocalDate): List<StatRow>

    fun addRejection(ref: String?, terms: String, createdAt: Instant)

    /** (createdAt DESC, id DESC) 순서로 [limit] 줄 */
    fun rejections(before: RejectionCursor?, limit: Int): List<RejectionRow>
}
