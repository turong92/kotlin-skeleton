package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.time.TimeProvider
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.mockito.Mockito

/** 집기는 `poll-interval` 마다, 정리(지난 잠금 복구 · 미처리 확인)는 `maintenance-interval` 마다 - 노는 큐가 2초마다 정리 쿼리를 보내지 않는다 */
class JobQueueMaintenanceIntervalTest {
    private val recoveries = AtomicInteger()
    private val unhandledChecks = AtomicInteger()

    private fun runUntil(properties: JobQueueProperties, claims: CountDownLatch, recovered: CountDownLatch) {
        val repository = Mockito.mock(JdbcJobRepository::class.java) { call ->
            when (call.method.name) {
                "recoverStale" -> { recoveries.incrementAndGet(); recovered.countDown(); StaleRecovery(0, emptyList()) }
                "deadenUnhandled" -> { unhandledChecks.incrementAndGet(); emptyList<Job>() }
                "claim" -> { claims.countDown(); emptyList<Job>() }
                else -> Mockito.RETURNS_DEFAULTS.answer(call)
            }
        }
        val worker = JobQueueWorker(repository, emptyList(), properties, TimeProvider { Instant.parse("2026-12-25T00:00:00Z") })
        worker.start()
        try {
            assertTrue(claims.await(10, TimeUnit.SECONDS), "집기 폴링은 poll-interval 대로 돈다")
            assertTrue(recovered.await(10, TimeUnit.SECONDS), "정리는 maintenance-interval 마다 다시 돈다")
        } finally {
            worker.stop()
        }
    }

    @Test
    fun `idle polls do not repeat the maintenance queries within the maintenance interval`() {
        runUntil(
            JobQueueProperties(pollInterval = Duration.ofMillis(10), maintenanceInterval = Duration.ofHours(1)),
            claims = CountDownLatch(10), recovered = CountDownLatch(1),
        )
        assertEquals(1, recoveries.get(), "첫 판에 한 번만")
        assertEquals(1, unhandledChecks.get())
    }

    @Test
    fun `maintenance runs again once the interval has passed`() {
        runUntil(
            JobQueueProperties(pollInterval = Duration.ofMillis(10), maintenanceInterval = Duration.ofMillis(30)),
            claims = CountDownLatch(1), recovered = CountDownLatch(3),
        )
    }
}
