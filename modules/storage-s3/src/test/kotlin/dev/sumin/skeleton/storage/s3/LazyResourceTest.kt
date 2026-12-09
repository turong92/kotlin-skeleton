package dev.sumin.skeleton.storage.s3

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class LazyResourceTest {
    private class Res : AutoCloseable {
        val closed = AtomicInteger()
        override fun close() { closed.incrementAndGet() }
    }

    @Test
    fun `closing an unused resource does not build it`() {
        val built = AtomicInteger()
        val lazy = LazyResource { built.incrementAndGet(); Res() }

        lazy.close()

        assertEquals(0, built.get())
    }

    @Test
    fun `concurrent first calls build once and the built one is closed once`() {
        val built = AtomicInteger()
        val lazy = LazyResource { built.incrementAndGet(); Thread.sleep(50); Res() }
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val results = (1..8).map { pool.submit<Res> { start.await(); lazy.get() } }
        start.countDown()
        val got = results.map { it.get() }
        pool.shutdown()

        assertEquals(1, built.get())
        got.forEach { assertSame(got.first(), it) }
        lazy.close()
        assertEquals(1, got.first().closed.get())
    }
}
