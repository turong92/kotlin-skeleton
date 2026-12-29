package dev.sumin.skeleton.follow.jdbc

import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.follow.Follow
import dev.sumin.skeleton.follow.FollowState
import dev.sumin.skeleton.follow.FollowStore
import dev.sumin.skeleton.follow.FollowTargetSource
import dev.sumin.skeleton.follow.Follows
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.transaction.support.TransactionTemplate

@SpringBootConfiguration
@EnableAutoConfiguration
class FollowJdbcTestApplication {
    /** `hidden` 으로 시작하는 id 만 볼 수 없다 */
    @Bean
    fun targets() = object : FollowTargetSource {
        override val kinds = setOf("author", "topic")
        override fun visible(viewerAccountId: String, kind: String, ids: Set<String>) = ids.filterNot { it.startsWith("hidden") }.toSet()
    }
}

/** 두 방언에서 같은 뜻인지 - 동시 팔로우 · 같은 시각 커서 · 여러 대상 한 번에 · 알림 받을 사람 · 지우기 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [FollowJdbcTestApplication::class])
class FollowDbTest {
    @Autowired lateinit var follows: Follows
    @Autowired lateinit var store: FollowStore
    @Autowired lateinit var erasure: AccountErasureListener
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var dialect: SqlDialect

    private val at = Instant.parse("2026-01-02T03:04:05.123456Z")

    private fun id() = UUID.randomUUID().toString()

    private fun <T> together(jobs: List<() -> T>): List<T> {
        val barrier = CyclicBarrier(jobs.size)
        val pool = Executors.newFixedThreadPool(jobs.size)
        try {
            return pool.invokeAll(jobs.map { job -> Callable { barrier.await(); job() } }, 60, TimeUnit.SECONDS).map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    /** 트랜잭션 밖이라 문장마다 연결 하나 */
    private fun counting(opened: AtomicInteger) = JdbcFollowStore(
        NamedParameterJdbcTemplate(object : DelegatingDataSource(dataSource) {
            override fun getConnection(): Connection = super.getConnection().also { opened.incrementAndGet() }
        }),
        dialect,
    )

    @Test
    fun `simultaneous follows leave one row and answer the same time`() {
        repeat(10) {
            val me = id()
            val answers = together(List(8) { { follows.follow(me, "author", "1") } })
            assertEquals(1, answers.toSet().size, answers.toString())
            assertEquals(1L, store.countOf(me))
        }
    }

    @Test
    fun `simultaneous follows and unfollows of one target do not fail`() {
        val target = id()
        repeat(10) {
            together(List(8) { i -> { follows.follow("$target-$i", "author", target); follows.unfollow("$target-$i", "author", target) } })
        }
        assertEquals(0L, follows.count("author", target))
    }

    @Test
    fun `kinds, accounts and letter case are kept apart`() {
        val me = "a-${id()}"
        follows.follow(me, "author", "ab")
        follows.follow(me, "author", "AB", alert = false)
        follows.follow(me.uppercase(), "topic", "ab")
        assertEquals(listOf(true, false, false), follows.state(me, "author", listOf("ab", "AB", "Ab")).values.map { it.alert })
        assertEquals(FollowState.NONE, follows.state(me, "topic", listOf("ab"))["ab"])
        follows.unfollow(me, "author", "AB")
        assertEquals(1L, store.countOf(me))
        assertEquals(false, follows.setAlert(me, "author", "ab", false).alert)
        assertEquals(false, follows.state(me, "author", listOf("ab")).getValue("ab").alert)
    }

    /** 다섯 줄이 같은 시각이고 쪽 경계가 그 안에 걸린다. 볼 수 없는 두 줄은 빠지지만 커서는 넘어간다 */
    @Test
    fun `the list neither skips nor repeats rows of the same time`() {
        val me = id()
        val sameTime = listOf("a", "b.1", "c", "hidden-1", "hidden-2")
        sameTime.shuffled().forEach { store.insert(Follow(me, "author", it, true, at)) }
        store.insert(Follow(me, "author", "newest", false, at.plusNanos(1_000)))
        store.insert(Follow(me, "author", "oldest", true, at.minusSeconds(1)))
        store.insert(Follow(me, "topic", "other", true, at))
        val seen = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = follows.list(me, "author", cursor, 2)
            seen += page.items.map { it.targetId }
            cursor = page.nextCursor
            pages++
        } while (cursor != null && pages < 10)
        assertEquals(listOf("newest", "c", "b.1", "a", "oldest"), seen)
        assertEquals(4, pages)
        assertEquals(at, follows.state(me, "author", listOf("c")).getValue("c").since)
    }

    @Test
    fun `many targets are read with one statement`() {
        val me = id()
        val ids = List(30) { id() }
        ids.forEach { store.insert(Follow(me, "author", it, true, at)) }
        val opened = AtomicInteger()
        val counted = counting(opened)
        assertEquals(ids.toSet(), counted.find(me, "author", ids + "nothing").keys)
        assertEquals(1, opened.get())
        assertEquals(ids.associateWith { 1L }, counted.followers("author", ids + "nothing"))
        assertEquals(2, opened.get())
        assertEquals(emptyMap(), counted.find(me, "author", emptyList()))
        assertEquals(emptyMap(), counted.followers("author", emptyList()))
    }

    @Test
    fun `the audience is everyone with alerts on, once each`() {
        val target = id()
        val on = List(7) { "acc-$it" }
        on.shuffled().forEach { follows.follow(it, "author", target) }
        follows.follow("acc-quiet", "author", target, alert = false)
        follows.follow("acc-elsewhere", "topic", target)
        val seen = mutableListOf<String>()
        var after: String? = null
        while (true) {
            val batch = follows.alertAudience("author", target, after, 3)
            assertTrue(batch.size <= 3)
            if (batch.isEmpty()) break
            seen += batch
            after = batch.last()
        }
        assertEquals(on, seen)
        assertEquals(8L, follows.count("author", target))
    }

    @Test
    fun `erasing an account and removing a target take only their own rows`() {
        val (me, other, target) = List(3) { id() }
        listOf("author", "topic").forEach { kind -> listOf(me, other).forEach { follows.follow(it, kind, target) } }
        repeat(2) { erasure.erase(ErasureRequest(me, "deleted:x")) }
        assertEquals(0L, store.countOf(me))
        assertEquals(2L, store.countOf(other))
        follows.removeTarget("author", target)
        assertEquals(0L, follows.count("author", target))
        assertEquals(1L, follows.count("topic", target))
    }

    /** MySQL utf8mb4_bin 은 끝 공백을 무시하고 비교한다 - "ab " 로 "ab" 의 줄에 닿으면 안 된다 */
    @Test
    fun `an id with outer spaces never reaches the row without them`() {
        val me = id()
        val target = id()
        follows.follow(me, "author", target)
        listOf<() -> Any?>(
            { follows.follow(me, "author", "$target ", alert = false) },
            { follows.setAlert(me, "author", "$target ", false) },
            { follows.unfollow(me, "author", "$target ") },
            { follows.removeTarget("author", "$target ") },
        ).forEach { call -> assertFailsWith<FieldValidationException> { call() } }
        assertEquals(true, follows.state(me, "author", listOf(target)).getValue(target).alert)
    }

    /** 부른 쪽 트랜잭션이 먼저 읽은 뒤 다른 요청이 넣었다 - MySQL 은 그 줄을 못 보지만 말한 알림 값은 남아야 한다 */
    @Test
    fun `the alert asked for is kept even when the transaction cannot see the row yet`() {
        val me = id()
        TransactionTemplate(DataSourceTransactionManager(dataSource)).execute {
            assertEquals(0L, store.countOf(me))
            together(listOf { follows.follow(me, "author", "1") })
            follows.follow(me, "author", "1", alert = false)
        }
        assertEquals(false, follows.state(me, "author", listOf("1")).getValue("1").alert)
    }

    /** 묶음 하나(500)를 넘는 줄을, 같은 줄을 건드리는 다른 요청과 겹쳐서 지운다 */
    @Test
    fun `removing a target does not collide with unfollow, alert changes or erasure`() {
        repeat(5) {
            val target = id()
            val accounts = List(600) { "$target-$it" }
            accounts.forEachIndexed { i, account -> store.insert(Follow(account, "author", target, i % 2 == 0, at)) }
            val removers = List(2) { { Thread.sleep(20); follows.removeTarget("author", target) } }   // 나머지가 한창일 때 끼어든다
            val togglers = List(6) { i -> { accounts.shuffled().forEach { store.setAlert(it, "author", target, i % 2 == 0) } } }
            val leavers = listOf(
                { accounts.shuffled().take(200).forEach { follows.unfollow(it, "author", target) } },
                { accounts.shuffled().take(200).forEach { erasure.erase(ErasureRequest(it, "deleted:x")) } },
            )
            together<Unit>(removers + togglers + leavers)
            assertEquals(0L, follows.count("author", target))
        }
    }

    /** 지운 뒤 커밋 전까지 이웃 대상의 팔로우를 막지 않는다 - 막으면 MySQL 에서 잠금 대기 시간을 다 채우고 실패한다 */
    @Test
    fun `removing a target leaves its neighbours free before the commit`() {
        val target = id()
        repeat(3) { follows.follow("$target-$it", "author", target) }
        TransactionTemplate(DataSourceTransactionManager(dataSource)).execute {
            follows.removeTarget("author", target)
            together(listOf { follows.follow(id(), "author", "$target-next") })
        }
        assertEquals(0L, follows.count("author", target))
        assertEquals(1L, follows.count("author", "$target-next"))
    }
}
