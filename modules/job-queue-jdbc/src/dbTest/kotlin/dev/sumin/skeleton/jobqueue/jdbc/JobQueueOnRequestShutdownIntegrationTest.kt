package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.wake.JobWake
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

/** 요청 구동에서 종료 신호 - 도는 작업이 강제 종료까지 끝나지 않아도, 시작 안 한 작업은 그 전에 시도를 쓰지 않고 돌아와 있어야 한다 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [JobQueueTestApplication::class], properties = ["skeleton.job-queue.worker-enabled=false"])
class JobQueueOnRequestShutdownIntegrationTest {
    @Autowired lateinit var queue: JobQueue
    @Autowired lateinit var repository: JdbcJobRepository
    @Autowired lateinit var properties: JobQueueProperties
    @Autowired lateinit var dataSource: DataSource

    private fun awaitPending(id: Long) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (repository.findById(id)!!.status != JobStatus.PENDING && System.nanoTime() < deadline) Thread.sleep(20)
        val job = repository.findById(id)!!
        assertEquals(JobStatus.PENDING, job.status)
        assertEquals(0, job.attempts)
    }

    @Test
    fun `unstarted jobs go back while the drained job still runs, and a stuck database does not hold the shutdown`() {
        val ids = (1..3).map { queue.enqueue("closing", """{"n":$it}""", maxAttempts = 1) }
        val handled = CopyOnWriteArrayList<Long>()
        val wakes = CopyOnWriteArrayList<Instant>()
        lateinit var worker: JobQueueWorker
        val handler = object : JobHandler {
            override val type = "closing"
            override fun handle(job: Job) {
                handled += job.id
                dataSource.connection.use { other ->
                    other.autoCommit = false
                    try {
                        // DB 가 답하지 않는 상황 - 마지막 줄을 남이 잠갔다
                        other.createStatement().use { it.execute("select 1 from jobs where id = ${ids[2]} for update") }
                        val stopper = Thread { worker.stop() }.apply { start() }
                        stopper.join(5_000)
                        assertTrue(!stopper.isAlive, "a slow database must not hold the shutdown")
                        awaitPending(ids[1]) // 이 작업은 아직 도는 중이다
                    } finally {
                        other.rollback()
                    }
                }
                awaitPending(ids[2])
            }
        }
        worker = JobQueueWorker(
            repository, listOf(handler), properties.copy(mode = JobQueueProperties.Mode.ON_REQUEST, batchSize = 3),
            TimeProvider { Instant.now() }, jobWake = JobWake { wakes += it },
        )
        worker.start()

        val result = worker.drain(Duration.ofSeconds(30))

        assertEquals(listOf(ids[0]), handled.toList(), "a job that went back is not started here any more")
        assertEquals(1, result.processed)
        assertEquals(JobStatus.DONE, repository.findById(ids[0])!!.status)
        ids.drop(1).forEach(::awaitPending)
        assertEquals(1, wakes.size, "the jobs that went back are asked for again")
        assertTrue(!wakes.single().isAfter(Instant.now()))
    }
}
