package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.time.TimeProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.mockito.Mockito

/**
 * CRaC 체크포인트 때 스프링이 일꾼을 멈췄다가 복원 뒤 다시 시작한다. 만들 때 정한 id 는 체크포인트에 굳어 같은 이미지에서 복원한
 * 인스턴스들이 같은 `locked_by` 로 서로의 임대를 자기 것으로 안다.
 */
class JobQueueWorkerIdTest {
    private fun worker(workerId: String = "") = JobQueueWorker(
        Mockito.mock(JdbcJobRepository::class.java), emptyList(),
        JobQueueProperties(mode = JobQueueProperties.Mode.ON_REQUEST, workerId = workerId), TimeProvider.systemUtc(),
    )

    @Test
    fun `a restart picks a new worker id`() {
        val worker = worker()
        worker.start()
        val first = worker.workerId
        worker.stop()
        worker.start()

        assertNotEquals(first, worker.workerId)
    }

    /** 잡을 집을 때의 id 와, 그 잡의 임대를 갱신 · 끝낼 때 쓴 id 가 같아야 한다 (다르면 0행 - 남의 것으로 알고 결과를 버려 다시 돈다) */
    private fun idsUsedAcrossARestartMidJob(start: (JobQueueWorker) -> Unit, jobs: Int): Pair<String, List<String>> {
        val claimedAs = mutableListOf<String>()
        val closedAs = mutableListOf<String>()
        val now = java.time.Instant.parse("2026-11-09T00:00:00Z")
        fun job(id: Long) = Job(id, "t", "{}", JobStatus.RUNNING, 1, 3, now, null, null, null, now, now)
        val repository = Mockito.mock(JdbcJobRepository::class.java) { call ->
            when (call.method.name) {
                "claim" -> { claimedAs += call.getArgument<String>(0); (1L..jobs).map(::job) }
                "claimOne" -> { claimedAs += call.getArgument<String>(0); job(1) }
                "renew", "markDone", "giveBack" -> { closedAs += call.getArgument<String>(1); true }
                "recoverStale" -> StaleRecovery(0, emptyList())
                "deadenUnhandled" -> emptyList<Job>()
                else -> null
            }
        }
        lateinit var worker: JobQueueWorker
        val restarting = object : JobHandler {
            override val type = "t"
            override fun handle(job: Job) {
                if (job.id == 1L) { worker.stop(); worker.start() }
            }
        }
        worker = JobQueueWorker(repository, listOf(restarting), JobQueueProperties(mode = JobQueueProperties.Mode.ON_REQUEST), TimeProvider.systemUtc())
        worker.start()
        start(worker)
        return claimedAs.single() to closedAs
    }

    @Test
    fun `a polled batch keeps the id it was claimed with even when the worker restarts mid-job`() {
        val (claimed, closed) = idsUsedAcrossARestartMidJob({ it.pollOnce() }, jobs = 2)

        assertEquals(listOf(claimed, claimed, claimed), closed) // 첫 잡의 renew · markDone, 멈출 때 돌려놓은 둘째 잡의 giveBack
    }

    @Test
    fun `runNow closes the job with the id it was claimed with even when the worker restarts mid-job`() {
        val (claimed, closed) = idsUsedAcrossARestartMidJob({ it.runNow("t", "{}") }, jobs = 1)

        assertEquals(listOf(claimed), closed)
    }

    @Test
    fun `a configured worker id is kept`() {
        val worker = worker(workerId = "blue")
        worker.start()
        worker.stop()
        worker.start()

        assertEquals("blue", worker.workerId)
    }
}
