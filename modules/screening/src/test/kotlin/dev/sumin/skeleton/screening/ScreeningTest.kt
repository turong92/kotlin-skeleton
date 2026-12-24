package dev.sumin.skeleton.screening

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.time.TimeProvider
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FakeScreeningStore : ScreeningStore {
    val terms = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, ScreeningTerm>()
    val stats = java.util.concurrent.ConcurrentHashMap<Triple<LocalDate, String, String>, Int>()
    val rejections = CopyOnWriteArrayList<RejectionRow>()
    var failReads = false

    override fun <T> transaction(block: () -> T): T = block()
    override fun terms(kind: String?): List<ScreeningTerm> {
        check(!failReads) { "db down" }
        return terms.values.filter { kind == null || it.kind == kind }.sortedWith(compareBy({ it.kind }, { it.normalized }))
    }
    override fun addTerm(term: ScreeningTerm): Boolean = terms.putIfAbsent(term.kind to term.normalized, term) == null
    override fun removeTerm(kind: String, normalized: String): Boolean = terms.remove(kind to normalized) != null
    override fun count(day: LocalDate, kind: String, term: String) { stats.merge(Triple(day, kind, term), 1, Int::plus) }
    override fun stats(from: LocalDate): List<StatRow> =
        stats.filterKeys { it.first >= from }.map { (k, n) -> StatRow(k.first, k.second, k.third, n) }.sortedByDescending { it.day }
    override fun addRejection(ref: String?, terms: String, createdAt: Instant) {
        rejections += RejectionRow(rejections.size + 1L, ref, terms, createdAt)
    }
    override fun rejections(before: RejectionCursor?, limit: Int): List<RejectionRow> =
        rejections.sortedWith(compareByDescending<RejectionRow> { it.createdAt }.thenByDescending { it.id })
            .filter { before == null || it.createdAt < before.createdAt || (it.createdAt == before.createdAt && it.id < before.id) }
            .take(limit)
}

class MutableTime(var instant: Instant = Instant.parse("2026-12-03T09:00:00Z")) : TimeProvider {
    override fun now(): Instant = instant
}

class RecordingAudit : OperatorAuditLog {
    val actions = CopyOnWriteArrayList<OperatorAction>()
    override fun record(action: OperatorAction) { actions += action }
}

class ScreeningTest {
    private val store = FakeScreeningStore()
    private val audit = RecordingAudit()
    private val time = MutableTime()
    private val screening = Screening(store, audit, time, ScreeningProperties())

    @Test
    fun `a term added by this instance is seen at once and removing it opens again`() {
        screening.addTerm("op", "block", " 새 말 ")
        assertEquals(listOf("새말"), screening.check("오늘 새말 이야").hits("block"))
        screening.removeTerm("op", "block", "새말")
        assertTrue(screening.check("오늘 새말 이야").isClean)
    }

    @Test
    fun `a row written straight to the table is not seen before reload and is after`() {
        assertTrue(screening.check("옛말").isClean)   // 첫 검사가 사전을 읽는다
        store.addTerm(ScreeningTerm("block", "옛말", "옛말"))
        assertTrue(screening.check("옛말").isClean, "an old dictionary until reload")
        screening.reload()
        assertEquals(listOf("옛말"), screening.check("옛말").hits("block"))
        store.removeTerm("block", "옛말")
        assertEquals(listOf("옛말"), screening.check("옛말").hits("block"), "still the loaded one")
        screening.reload()
        assertTrue(screening.check("옛말").isClean)
    }

    @Test
    fun `a term shorter than two or longer than fifty letters is refused with 400, fifty is fine`() {
        listOf("가", " . ", "가".repeat(51)).forEach {
            val e = assertFailsWith<FieldValidationException> { screening.addTerm("op", "block", it) }
            assertEquals("term", e.field)
        }
        screening.addTerm("op", "block", "가나".repeat(25))
        assertTrue(audit.actions.size == 1)
    }

    @Test
    fun `a kind outside the pattern is refused`() {
        listOf("", "1abc", "has space", "x".repeat(41)).forEach {
            assertEquals("kind", assertFailsWith<FieldValidationException> { screening.addTerm("op", it, "새말") }.field, it)
        }
    }

    @Test
    fun `adding the same term twice leaves one row and one audit line`() {
        screening.addTerm("op", "block", "새말")
        screening.addTerm("op", "block", " 새말 ")
        assertEquals(1, store.terms("block").size)
        assertEquals(listOf("screening.term.added"), audit.actions.map { it.action })
    }

    @Test
    fun `removing a missing term is 404`() {
        assertFailsWith<ApplicationException> { screening.removeTerm("op", "block", "없는말") }
    }

    @Test
    fun `an audit line names the kind and the operator and never the text of a user`() {
        screening.addTerm("acc_op", "crisis", "새말")
        val a = audit.actions.single()
        assertEquals("acc_op", a.actorId)
        assertEquals("screening", a.targetType)
        assertEquals("crisis:새말", a.targetId)
    }

    @Test
    fun `a failed first read leaves an empty dictionary and is retried on the next check`() {
        store.addTerm(ScreeningTerm("block", "새말", "새말"))
        store.failReads = true
        assertTrue(screening.check("새말").isClean)
        store.failReads = false
        assertEquals(listOf("새말"), screening.check("새말").hits("block"))
    }

    @Test
    fun `stats count per day kind and term and the summary starts at the asked day`() {
        screening.count("blocked", "무료상담")
        screening.count("blocked", "무료상담")
        time.instant = Instant.parse("2026-12-04T01:00:00Z")
        screening.count("opened")
        val rows = screening.stats(days = 7)
        assertEquals(setOf(StatRow(LocalDate.parse("2026-12-03"), "blocked", "무료상담", 2), StatRow(LocalDate.parse("2026-12-04"), "opened", "", 1)), rows.toSet())
        assertEquals(1, screening.stats(days = 1).size)
    }

    @Test
    fun `stats days outside 1 to 90 are refused`() {
        assertFailsWith<FieldValidationException> { screening.stats(0) }
        assertFailsWith<FieldValidationException> { screening.stats(91) }
    }

    @Test
    fun `rejections page by created time then id, newest first, without skipping a tie`() {
        val t = time.instant
        repeat(3) { store.addRejection("e$it", "x", t) }          // 같은 시각 셋: id 1 2 3
        store.addRejection("late", "y", t.plusSeconds(5))          // id 4
        val first = screening.rejections(null, 2)
        assertEquals(listOf(4L, 3L), first.rows.map { it.id })
        val second = screening.rejections(first.nextCursor, 2)
        assertEquals(listOf(2L, 1L), second.rows.map { it.id })
        assertFalse(second.nextCursor != null)
    }

    @Test
    fun `a broken cursor is 400`() {
        assertFailsWith<FieldValidationException> { screening.rejections("nonsense", 5) }
        assertFailsWith<FieldValidationException> { screening.rejections("${Long.MIN_VALUE}_1", 5) }   // 읽히지만 DB 가 못 받는 시각
    }
}
