package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** 관리용 읽기(목록 · 상세 · 종류×상태 개수)와 DEAD 다시 시도 — PostgreSQL / MySQL 두 벌 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [JobQueueTestApplication::class], properties = ["skeleton.job-queue.worker-enabled=false"])
class JobAdminDbTest {
    @Autowired lateinit var repository: JdbcJobRepository
    @Autowired lateinit var reader: JdbcJobAdminReader
    @Autowired lateinit var admin: JobAdminService
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val t0 = Instant.parse("2026-12-01T00:00:00Z")

    @BeforeEach
    fun reset() {
        jdbc.sql("delete from jobs").update()
    }

    private fun dead(type: String, at: Instant = t0, error: String = "boom"): Long {
        val id = repository.insert(type, """{"k":1}""", at, 3, at)
        val claimed = repository.claim("w", 10, at).single { it.id == id }
        assertTrue(repository.markDead(id, "w", claimed.attempts, error, at.plusSeconds(1)))
        return id
    }

    @Test
    fun `lists newest updated first, filters by status and type, and pages with a total`() {
        val old = dead("mail", t0)
        val newer = dead("mail", t0.plusSeconds(100))
        val other = dead("push", t0.plusSeconds(50))
        val pending = repository.insert("mail", "{}", t0, 3, t0.plusSeconds(200))

        assertEquals(listOf(pending, newer, other, old), reader.page(JobFilter(), 0, 50).items.map { it.id })
        assertEquals(listOf(newer, old), reader.page(JobFilter(status = JobStatus.DEAD, type = "mail"), 0, 50).items.map { it.id })
        val p = reader.page(JobFilter(status = JobStatus.DEAD), 1, 2)
        assertEquals(3, p.total)
        assertEquals(listOf(old), p.items.map { it.id })
        assertEquals("boom", reader.get(old)!!.lastError)
        assertNull(reader.get(-1))
    }

    @Test
    fun `counts per type and status leave out done`() {
        dead("mail"); dead("mail"); dead("push")
        repository.insert("mail", "{}", t0, 3, t0)
        val done = repository.insert("mail", "{}", t0, 3, t0)
        repository.claim("w", 10, t0).first { it.id == done }.let { repository.markDone(it.id, "w", it.attempts, t0) }

        val counts = reader.counts().associate { (it.type to it.status) to it.count }
        assertEquals(2L, counts[("mail" to JobStatus.DEAD)])
        assertEquals(1L, counts[("push" to JobStatus.DEAD)])
        assertEquals(false, counts.keys.any { it.second == JobStatus.DONE })
    }

    @Test
    fun `retry puts a dead job back with a fresh attempt budget, and only dead ones`() {
        val id = dead("mail")
        val pending = repository.insert("mail", "{}", t0, 3, t0)

        val retried = admin.retry(id)
        assertEquals(JobStatus.PENDING, retried.status)
        assertEquals(0, retried.attempts)
        assertNull(retried.lockedBy)
        assertEquals(JobStatus.PENDING, reader.get(id)!!.status)

        // DEAD 가 아닌 것은 건드리지 않는다 — 이미 되살린 것 · 대기 · 실행 중 · 끝남
        val running = repository.insert("mail", """{"r":1}""", t0, 3, t0).also { checkNotNull(repository.claimOne("w", "mail", """{"r":1}""", t0)) }
        val done = repository.insert("mail", """{"d":1}""", t0, 3, t0).also {
            repository.claimOne("w", "mail", """{"d":1}""", t0)!!.let { c -> repository.markDone(c.id, "w", c.attempts, t0) }
        }
        val before = listOf(id, pending, running, done).associateWith { reader.get(it) }
        listOf(id, pending, running, done).forEach { assertFailsWith<JobNotRetryableException> { admin.retry(it) } }
        assertEquals(before, listOf(id, pending, running, done).associateWith { reader.get(it) })
        assertEquals(JobStatus.RUNNING, reader.get(running)!!.status)
        assertEquals(JobStatus.DONE, reader.get(done)!!.status)
        assertFailsWith<JobNotFoundException> { admin.retry(-1) }
    }

    @Test
    fun `retry wakes the worker and the wake hook only after the surrounding transaction commits`() {
        val wakes = mutableListOf<Instant>()
        var signals = 0
        val service = JobAdminService(repository, TimeProvider { t0 }, onRetried = { signals++ }, jobWake = { wakes += it })
        val inTx = TransactionTemplate(transactionManager)

        val rolledBack = dead("mail")
        runCatching { inTx.executeWithoutResult { service.retry(rolledBack); error("롤백") } }
        assertEquals(JobStatus.DEAD, reader.get(rolledBack)!!.status)
        assertEquals(0, signals + wakes.size)

        val committed = dead("mail")
        inTx.executeWithoutResult {
            service.retry(committed)
            assertEquals(0, signals + wakes.size) // 아직 커밋 전
        }
        assertEquals(1, signals)
        assertEquals(listOf(t0), wakes)

        assertFailsWith<JobNotRetryableException> { service.retry(committed) }
        assertEquals(1, signals)
    }
}
