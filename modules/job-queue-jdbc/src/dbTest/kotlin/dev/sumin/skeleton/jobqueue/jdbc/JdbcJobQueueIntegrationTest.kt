package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import

/** 실제 DB(Testcontainers — postgresTest · mysqlTest 두 벌) 에서 claim / 재시도 백오프 / DEAD / 스테일 복구 / SKIP LOCKED 를 검증. 워커 스레드는 끄고 pollOnce 로 직접 돌린다. */
@Import(DbTestcontainers::class, JdbcJobQueueIntegrationTest.Fixtures::class)
@SpringBootTest(
    classes = [JobQueueTestApplication::class],
    properties = [
        "skeleton.job-queue.worker-enabled=false",
        "skeleton.job-queue.max-attempts=3",
        "skeleton.job-queue.backoff.initial=10s",
        "skeleton.job-queue.backoff.multiplier=2",
        "skeleton.job-queue.stale-lock-timeout=5m",
    ],
)
class JdbcJobQueueIntegrationTest {
    class MutableTime(var now: Instant = Instant.parse("2026-09-10T00:00:00Z")) : TimeProvider {
        override fun now(): Instant = now
    }

    class RecordingHandler(override val type: String, private val failUntilAttempt: Int = 0, private val permanent: Boolean = false) : JobHandler {
        val handled = CopyOnWriteArrayList<Job>()
        override fun handle(job: Job) {
            handled += job
            if (permanent) throw PermanentJobFailureException("never")
            if (job.attempts <= failUntilAttempt) throw IllegalStateException("boom attempt ${job.attempts}")
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class Fixtures {
        @Bean fun time() = MutableTime()
        @Bean fun okHandler() = RecordingHandler("ok")
        @Bean fun flakyHandler() = RecordingHandler("flaky", failUntilAttempt = 2)
        @Bean fun alwaysFailHandler() = RecordingHandler("always-fail", failUntilAttempt = 99)
        @Bean fun permanentHandler() = RecordingHandler("permanent", permanent = true)
    }

    @Autowired lateinit var queue: JobQueue
    @Autowired lateinit var repository: JdbcJobRepository
    @Autowired lateinit var properties: JobQueueProperties
    @Autowired lateinit var time: MutableTime
    @Autowired lateinit var handlers: List<JobHandler>

    private fun worker(id: String = "w1") = JobQueueWorker(repository, handlers, properties, time)

    @Test
    fun `성공한 잡은 DONE, 미래 잡은 시각이 될 때까지 안 잡힌다`() {
        val id = queue.enqueue("ok", """{"n":1}""")
        val future = queue.enqueue("ok", """{"n":2}""", runAt = time.now.plus(Duration.ofHours(1)))

        assertEquals(1, worker().pollOnce())
        assertEquals(JobStatus.DONE, repository.findById(id)!!.status)
        assertEquals(JobStatus.PENDING, repository.findById(future)!!.status)

        time.now = time.now.plus(Duration.ofHours(1))
        assertEquals(1, worker().pollOnce())
        assertEquals(JobStatus.DONE, repository.findById(future)!!.status)
    }

    @Test
    fun `drain 은 밀린 일감을 판마다 한 묶음씩 비울 때까지 처리하고 끝난다`() {
        val ids = (1..3).map { queue.enqueue("ok", """{"n":$it}""") }
        val oneByOne = JobQueueWorker(repository, handlers, properties.copy(batchSize = 1), time)

        val result = oneByOne.drain(Duration.ofSeconds(30))

        assertEquals(3, result.processed)
        assertEquals(4, result.rounds) // 셋 + 빈 판 하나
        assertEquals(false, result.timedOut)
        ids.forEach { assertEquals(JobStatus.DONE, repository.findById(it)!!.status) }
    }

    @Test
    fun `drain 의 시간 한도는 새 판을 시작하기 전에 본다 - 한도가 다 되면 남은 일감을 두고 timedOut 으로 끝난다`() {
        val ids = (1..3).map { queue.enqueue("ok", """{"n":$it}""") }
        val oneByOne = JobQueueWorker(repository, handlers, properties.copy(batchSize = 1), time)

        val first = oneByOne.drain(Duration.ZERO) // 한 판은 돌고(이미 집은 일감은 끝까지) 다음 판은 시작하지 않는다

        assertEquals(1, first.processed)
        assertEquals(1, first.rounds)
        assertEquals(true, first.timedOut)
        assertEquals(listOf(JobStatus.DONE, JobStatus.PENDING, JobStatus.PENDING), ids.map { repository.findById(it)!!.status })

        val rest = oneByOne.drain(Duration.ofSeconds(30)) // 다음 호출이 이어받는다
        assertEquals(2, rest.processed)
        ids.forEach { assertEquals(JobStatus.DONE, repository.findById(it)!!.status) }
    }

    @Test
    fun `요청 구동 모드는 폴링 스레드를 띄우지 않지만 drain 은 일한다`() {
        val id = queue.enqueue("ok", "{}")
        val onRequest = JobQueueWorker(repository, handlers, properties.copy(mode = JobQueueProperties.Mode.ON_REQUEST, pollInterval = Duration.ofMillis(10)), time)
        onRequest.start()
        try {
            Thread.sleep(300) // 폴링이 있었다면 그 사이 집었을 것이다
            assertEquals(JobStatus.PENDING, repository.findById(id)!!.status)
            assertEquals(1, onRequest.drain(Duration.ofSeconds(30)).processed)
            assertEquals(JobStatus.DONE, repository.findById(id)!!.status)
        } finally {
            onRequest.stop()
        }
    }

    @Test
    fun `실패하면 attempts 가 오르고 백오프 뒤 재시도, 결국 성공`() {
        val id = queue.enqueue("flaky", "{}")

        worker().pollOnce()
        var job = repository.findById(id)!!
        assertEquals(JobStatus.PENDING, job.status)
        assertEquals(1, job.attempts)
        assertEquals(time.now.plus(Duration.ofSeconds(10)), job.nextRunAt)
        assertTrue(job.lastError!!.contains("boom attempt 1"))

        assertEquals(0, worker().pollOnce()) // 아직 백오프 중
        time.now = time.now.plus(Duration.ofSeconds(10))
        worker().pollOnce()
        job = repository.findById(id)!!
        assertEquals(2, job.attempts)
        assertEquals(time.now.plus(Duration.ofSeconds(20)), job.nextRunAt) // initial * multiplier

        time.now = time.now.plus(Duration.ofSeconds(20))
        worker().pollOnce()
        assertEquals(JobStatus.DONE, repository.findById(id)!!.status)
    }

    @Test
    fun `max-attempts 를 넘기면 DEAD, PermanentJobFailureException 은 즉시 DEAD`() {
        val id = queue.enqueue("always-fail", "{}")
        repeat(3) {
            worker().pollOnce()
            time.now = time.now.plus(Duration.ofHours(1))
        }
        val dead = repository.findById(id)!!
        assertEquals(JobStatus.DEAD, dead.status)
        assertEquals(3, dead.attempts)

        val permanent = queue.enqueue("permanent", "{}")
        worker().pollOnce()
        assertEquals(JobStatus.DEAD, repository.findById(permanent)!!.status)
        assertEquals(1, repository.findById(permanent)!!.attempts)
    }

    @Test
    fun `핸들러 없는 타입은 집지 않고 둔다 - DEAD 는 기한이 지난 뒤`() {
        val id = queue.enqueue("unknown-type", "{}")
        assertEquals(0, worker().pollOnce())
        assertEquals(JobStatus.PENDING, repository.findById(id)!!.status)
        // 이 클래스는 줄을 지우지 않고 시간을 앞으로만 돌리므로, 다른 시험에 남지 않게 여기서 치운다
        time.now = time.now.plus(Duration.ofDays(2))
        worker().pollOnce()
        assertEquals(JobStatus.DEAD, repository.findById(id)!!.status)
    }

    @Test
    fun `두 워커가 동시에 claim 해도 같은 잡을 두 번 집지 않는다 (FOR UPDATE SKIP LOCKED)`() {
        val ids = (1..6).map { queue.enqueue("ok", """{"i":$it}""") }.toSet()
        val a = repository.claim("A", 4, time.now)
        val b = repository.claim("B", 4, time.now)
        assertEquals(4, a.size)
        assertEquals(2, b.size)
        assertEquals(ids, (a + b).map { it.id }.toSet())
        assertTrue((a + b).all { it.status == JobStatus.RUNNING && it.attempts == 1 })
    }

    @Test
    fun `죽은 워커가 남긴 RUNNING 은 stale-lock-timeout 뒤 PENDING 으로 복구된다`() {
        val id = queue.enqueue("ok", "{}")
        val claimed = repository.claim("dead-worker", 1, time.now)
        assertEquals(1, claimed.size)
        assertNotNull(repository.findById(id)!!.lockedAt)

        time.now = time.now.plus(Duration.ofMinutes(6))
        assertEquals(1, worker("w2").pollOnce()) // recoverStale → PENDING → 같은 poll 에서 잡아서 DONE
        assertEquals(JobStatus.DONE, repository.findById(id)!!.status)
    }
}
