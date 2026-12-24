package dev.sumin.skeleton.screening.jdbc

import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import dev.sumin.skeleton.screening.Screening
import dev.sumin.skeleton.screening.ScreeningStore
import dev.sumin.skeleton.screening.ScreeningTerm
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate

/** 두 방언에서 같은 뜻인지 - 한글 왕복 · 같은 말 두 번 · 횟수가 겹쳐도 안 잃음 · 같은 시각 거절 기록의 키셋 · 표에 직접 쓴 사전은 reload 뒤에 보임 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [ScreeningJdbcTestApplication::class])
class ScreeningStoreDbTest {
    @Autowired lateinit var store: ScreeningStore
    @Autowired lateinit var screening: Screening
    @Autowired lateinit var jdbc: JdbcTemplate

    @Test
    fun `terms round-trip in korean, the same term twice is one row, and removing it returns true once`() {
        assertTrue(store.addTerm(ScreeningTerm("block", "무료상담", "무료 상담")))
        assertFalse(store.addTerm(ScreeningTerm("block", "무료상담", "무료 상담")))
        store.addTerm(ScreeningTerm("crisis", "무료상담", "다른 종류"))
        assertEquals(listOf("무료 상담"), store.terms("block").map { it.term })
        assertEquals(2, store.terms().size)
        assertTrue(store.removeTerm("block", "무료상담"))
        assertFalse(store.removeTerm("block", "무료상담"))
    }

    @Test
    fun `a row written straight into the table is seen after reload only`() {
        assertTrue(screening.check("직접넣은말").isClean)
        jdbc.update("insert into screening_terms (kind, normalized, term) values ('block', '직접넣은말', '직접 넣은 말')")
        assertTrue(screening.check("직접넣은말").isClean, "the old dictionary until reload")
        screening.reload()
        assertEquals(listOf("직접넣은말"), screening.check("직접 넣은 말").hits("block"))
        jdbc.update("delete from screening_terms where normalized = '직접넣은말'")
        screening.reload()
        assertTrue(screening.check("직접넣은말").isClean)
    }

    @Test
    fun `counts from many threads on a fresh day are not lost`() {
        val day = LocalDate.parse("2026-12-03")
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val jobs = (1..40).map { pool.submit { start.await(); store.count(day, "blocked", "무료상담") } }
        start.countDown()
        jobs.forEach { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(40, store.stats(day).single { it.kind == "blocked" && it.term == "무료상담" }.count)
    }

    @Test
    fun `rejections page newest first through ties without skipping or repeating a row`() {
        val t = Instant.parse("2026-12-03T09:00:00.123456Z")
        repeat(3) { store.addRejection("tie$it", "x", t) }
        store.addRejection("late", "무료상담,시발", t.plusSeconds(5))
        val first = store.rejections(null, 2)
        assertEquals(listOf("late", "tie2"), first.map { it.ref })
        assertEquals("무료상담,시발", first[0].terms)
        assertEquals(t.plusSeconds(5), first[0].createdAt)
        val second = store.rejections(dev.sumin.skeleton.screening.RejectionCursor(first.last().createdAt, first.last().id), 5)
        assertEquals(listOf("tie1", "tie0"), second.map { it.ref })
    }
}
