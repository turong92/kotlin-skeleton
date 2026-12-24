package dev.sumin.skeleton.common.wake

import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory
import org.springframework.mock.env.MockEnvironment
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler

class RepeatingTasksTest {
    private class Recorded(val task: Runnable, val start: Instant, val delay: Duration)

    private class RecordingScheduler : ThreadPoolTaskScheduler() {
        val recorded = mutableListOf<Recorded>()
        override fun scheduleWithFixedDelay(task: Runnable, startTime: Instant, delay: Duration): ScheduledFuture<*> {
            recorded += Recorded(task, startTime, delay)
            return Done
        }
    }

    private object Done : CompletableFuture<Unit>(), ScheduledFuture<Unit> {
        private fun readResolve(): Any = Done
        override fun getDelay(unit: java.util.concurrent.TimeUnit) = 0L
        override fun compareTo(other: Delayed) = 0
    }

    private val log = LoggerFactory.getLogger(javaClass)
    private val scheduler = RecordingScheduler()
    private val registry = ProjectRegistry.from(
        MockEnvironment()
            .withProperty("skeleton.projects.a.hosts[0]", "a.test").withProperty("skeleton.projects.a.schema", "pa")
            .withProperty("skeleton.projects.b.hosts[0]", "b.test").withProperty("skeleton.projects.b.schema", "pb"),
    )

    @Test
    fun `the first run waits one interval unless told otherwise, and a failing run does not escape`() {
        val before = Instant.now()
        scheduler.repeat("x cleanup", Duration.ofHours(1), log) { error("boom") }
        scheduler.repeat("y cleanup", Duration.ofHours(1), log, firstAfter = Duration.ofMinutes(5)) { }
        val (first, second) = scheduler.recorded
        assertEquals(listOf(Duration.ofHours(1), Duration.ofHours(1)), listOf(first.delay, second.delay))
        assertTrue(first.start in before.plus(Duration.ofHours(1))..Instant.now().plus(Duration.ofHours(1)))
        assertTrue(second.start in before.plus(Duration.ofMinutes(5))..Instant.now().plus(Duration.ofMinutes(5)))
        first.task.run()
    }

    @Test
    fun `one failing project is reported and does not skip the next ones`() {
        val ran = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val failure = registry.runEach({ project, _ -> failed += project.id }) {
            ran += ProjectContext.current().id
            if (ran.size == 1) error("boom")
        }
        assertEquals(listOf("a", "b"), ran.sorted())
        assertEquals(listOf(ran.first()), failed)
        assertEquals("boom", failure?.message)
    }

    @Test
    fun `without projects it runs once and the exception is the caller's`() {
        val none: ProjectRegistry? = null
        var runs = 0
        assertNull(none.runEach({ _, _ -> }) { runs++ })
        assertEquals(1, runs)
        assertFailsWith<IllegalStateException> { none.runEach({ _, _ -> }) { error("boom") } }
    }
}
