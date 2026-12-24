package dev.sumin.skeleton.screening

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.TimeIdCursor
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.time.TimeProvider
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * 말 걸러내기의 얼굴. 앱은 [check] 로 글을 검사하고, 다른 곳(어드민 서버 · 표에 직접 쓴 사람)이 사전을 고쳤으면 [reload] 로 다시 읽는다.
 * 사전은 메모리에 있다 - 이 인스턴스에서 [addTerm] · [removeTerm] 한 것은 바로 보이고, 다른 데서 고친 것은 [reload] 때 보인다.
 * 첫 검사 때 한 번 읽고, 못 읽었으면 빈 사전으로 지나가며(글을 막지 않는다) 다음 검사에서 다시 읽는다.
 */
class Screening(
    private val store: ScreeningStore,
    private val audit: OperatorAuditLog,
    private val time: TimeProvider,
    private val properties: ScreeningProperties,
) {
    private val log = LoggerFactory.getLogger(Screening::class.java)

    /** 프로젝트마다 DB 가 따로라 사전을 프로젝트마다 둔다(프로젝트 밖이면 하나) */
    private class Slot {
        val dictionary = ScreeningDictionary()
        @Volatile var loaded = false
    }

    private val slots = ConcurrentHashMap<String, Slot>()

    private fun slot() = slots.computeIfAbsent(ProjectContext.scopedKey("screening")) { Slot() }

    fun check(text: String, deep: Boolean = true): ScreeningResult {
        val slot = slot()
        if (!slot.loaded) {
            try { load(slot) } catch (e: Exception) { log.warn("screening dictionary could not be read - passing with an empty one until the next check", e) }
        }
        return slot.dictionary.check(text, deep)
    }

    /** 표에서 사전을 다시 읽는다. 읽기에 실패하면 예외 - 옛 사전은 그대로 남는다 */
    fun reload() = load(slot())

    private fun load(slot: Slot) {
        slot.dictionary.replace(store.terms().groupBy({ it.kind }, { it.normalized }))
        slot.loaded = true
    }

    fun terms(kind: String? = null): List<ScreeningTerm> = store.terms(kind)

    fun addTerm(actor: String, kind: String, term: String): ScreeningTerm {
        requireKind(kind)
        val normalized = ScreenText.normalize(term)
        if (normalized.length !in properties.minTermLength..properties.maxTermLength) {
            throw FieldValidationException("term", "Size", "A term is ${properties.minTermLength}..${properties.maxTermLength} letters after normalizing")
        }
        val row = ScreeningTerm(kind, normalized, term.trim().take(MAX_RAW))
        store.transaction {
            if (store.addTerm(row)) audit.record(OperatorAction(actor, "screening.term.added", TARGET, "$kind:$normalized".take(MAX_TARGET), mapOf("kind" to kind)))
        }
        reloadAfterWrite()
        return row
    }

    fun removeTerm(actor: String, kind: String, term: String) {
        requireKind(kind)
        val normalized = ScreenText.normalize(term)
        val removed = store.transaction {
            store.removeTerm(kind, normalized).also {
                if (it) audit.record(OperatorAction(actor, "screening.term.removed", TARGET, "$kind:$normalized".take(MAX_TARGET), mapOf("kind" to kind)))
            }
        }
        if (!removed) throw ApplicationException("No term '$term' in '$kind'", PlatformErrorCode.NOT_FOUND)
        reloadAfterWrite()
    }

    /** 쓴 직후의 다시 읽기 - 실패해도 쓴 것은 이미 저장됐으니 오류로 돌려주지 않는다(다음 [reload] 가 맞춘다) */
    private fun reloadAfterWrite() {
        try { reload() } catch (e: Exception) { log.warn("screening dictionary reload after a change failed", e) }
    }

    /** 오늘(UTC) 횟수를 하나 올린다. 통계 때문에 글 처리가 막히면 안 되므로 실패는 로그만 남긴다 */
    fun count(kind: String, term: String = "") {
        try { store.count(today(), kind.take(MAX_KIND), term.take(MAX_STAT_TERM)) } catch (e: Exception) { log.warn("screening stat could not be counted", e) }
    }

    /** 거절 한 건을 남긴다. [ref] 는 앱이 알아볼 참조(글 id 등), 글 본문은 받지 않는다. 실패는 로그만 */
    fun recordRejection(ref: String?, terms: Collection<String>) {
        try { store.addRejection(ref?.take(MAX_REF), terms.joinToString(",").take(MAX_TERMS), time.now()) } catch (e: Exception) { log.warn("screening rejection could not be recorded", e) }
    }

    /** 오늘을 포함한 최근 [days]일(1..90) */
    fun stats(days: Int): List<StatRow> {
        if (days !in 1..MAX_DAYS) throw FieldValidationException("days", "Range", "days is 1..$MAX_DAYS")
        return store.stats(today().minusDays(days - 1L))
    }

    fun rejections(cursor: String?, size: Int): RejectionPage {
        if (size !in 1..MAX_SIZE) throw FieldValidationException("size", "Range", "size is 1..$MAX_SIZE")
        val rows = store.rejections(cursor?.let(::parseCursor), size + 1)
        val page = rows.take(size)
        return RejectionPage(page, if (rows.size > size) page.last().let { "${micros(it.createdAt)}_${it.id}" } else null)
    }

    private fun today(): LocalDate = time.now().atZone(ZoneOffset.UTC).toLocalDate()

    private fun requireKind(kind: String) {
        if (!KIND.matches(kind)) throw FieldValidationException("kind", "Pattern", "kind is a letter then up to 39 of letters, digits, '.', '_', '-'")
    }

    private fun parseCursor(cursor: String): RejectionCursor {
        val parts = cursor.split('_')
        val micros = parts.getOrNull(0)?.toLongOrNull()
        val id = parts.getOrNull(1)?.toLongOrNull()
        val at = micros?.let { Instant.EPOCH.plus(it, ChronoUnit.MICROS) }
        if (parts.size != 2 || at == null || !TimeIdCursor.storable(at) || id == null) throw FieldValidationException("cursor", "Invalid", "cursor is the nextCursor of a previous page")
        return RejectionCursor(at, id)
    }

    private fun micros(at: Instant): Long = ChronoUnit.MICROS.between(Instant.EPOCH, at)

    companion object {
        private val KIND = Regex("[A-Za-z][A-Za-z0-9._-]{0,39}")
        private const val TARGET = "screening"
        private const val MAX_RAW = 200
        private const val MAX_TARGET = 128
        private const val MAX_KIND = 40
        private const val MAX_STAT_TERM = 100
        private const val MAX_REF = 128
        private const val MAX_TERMS = 500
        private const val MAX_DAYS = 90
        private const val MAX_SIZE = 100
    }
}
