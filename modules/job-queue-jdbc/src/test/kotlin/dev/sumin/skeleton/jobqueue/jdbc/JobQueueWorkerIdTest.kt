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

    @Test
    fun `a configured worker id is kept`() {
        val worker = worker(workerId = "blue")
        worker.start()
        worker.stop()
        worker.start()

        assertEquals("blue", worker.workerId)
    }
}
