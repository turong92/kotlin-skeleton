package dev.sumin.skeleton.tagging.jdbc

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import dev.sumin.skeleton.tagging.ContentTags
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
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

@SpringBootConfiguration
@EnableAutoConfiguration
class TaggingJdbcTestApplication

/** 두 방언에서 같은 뜻인지 - 통째 교체 · 동시 교체 · 호출자 트랜잭션 · 커서 · 여러 대상 한 번에 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [TaggingJdbcTestApplication::class])
class TaggingDbTest {
    @Autowired lateinit var tags: ContentTags
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var transactions: PlatformTransactionManager
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var dialect: SqlDialect

    private fun id() = UUID.randomUUID().toString()
    private fun codes(id: String) = tags.of("article", id).map { it.code }

    private fun <T> together(jobs: List<() -> T>): List<T> {
        val barrier = CyclicBarrier(jobs.size)
        val pool = Executors.newFixedThreadPool(jobs.size)
        try {
            return pool.invokeAll(jobs.map { job -> Callable { barrier.await(); job() } }, 60, TimeUnit.SECONDS).map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `replaces the whole list and keeps kinds and ids apart`() {
        val one = id()
        tags.replace("article", one, listOf("slow", "travel", "slow"))
        tags.replace("article", one.uppercase(), listOf("calm"))
        tags.replace("guide", one, listOf("travel"))
        assertEquals(listOf("travel", "slow"), codes(one))
        tags.replace("article", one, listOf("travel", "food"))
        assertEquals(listOf("travel", "food"), codes(one))
        assertEquals(listOf("calm"), codes(one.uppercase()))
        tags.remove("article", one)
        assertEquals(emptyList(), codes(one))
        assertEquals(listOf("travel"), tags.of("guide", one).map { it.code })
    }

    @Test
    fun `simultaneous replaces of one target leave exactly one of the lists`() {
        val lists = listOf(listOf("travel", "food", "music"), listOf("calm", "bright", "slow"))
        repeat(20) {
            val one = id()
            together(List(8) { i -> { tags.replace("article", one, lists[i % 2]) } })
            assertTrue(codes(one) in lists, codes(one).toString())
        }
    }

    /** MySQL 의 간격 잠금 - 새 대상이 이웃해도 서로 물리지 않는다 */
    @Test
    fun `simultaneous replaces of neighbouring new targets do not deadlock`() {
        repeat(20) {
            val prefix = id()
            together(List(8) { i -> { repeat(2) { n -> tags.replace("article", "$prefix-$i", if (n == 0) listOf("travel", "slow") else listOf("food")) } } })
            assertEquals(List(8) { listOf("food") }, List(8) { codes("$prefix-$it") })
        }
    }

    /** 호출자의 트랜잭션이 먼저 읽어 둔 옛 모습(MySQL REPEATABLE READ)이 결과에 섞이지 않는다 */
    @Test
    fun `a caller transaction that read before another replace still ends with its own list`() {
        val one = id()
        tags.replace("article", one, listOf("travel"))
        TransactionTemplate(transactions).executeWithoutResult {
            assertEquals(listOf("travel"), codes(one))
            together(listOf { tags.replace("article", one, listOf("calm", "bright", "slow")) })
            assertEquals(listOf("food"), tags.replace("article", one, listOf("food")).map { it.code })
        }
        assertEquals(listOf("food"), codes(one))
    }

    /** 문서가 시키는 대로(READ COMMITTED · 순서) 여러 대상을 바꾸는 동안 이웃 대상을 바꾸는 요청이 기다리거나 물리지 않는다 */
    @Test
    fun `a transaction over many targets does not hold up its neighbours`() {
        val prefix = id()
        val many = TransactionTemplate(transactions).apply { isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED }
        many.executeWithoutResult {
            tags.replace("article", "$prefix-1", listOf("travel"))
            together(listOf { tags.replace("article", "$prefix-2", listOf("food")) })
            tags.replace("article", "$prefix-2", listOf("calm"))
        }
        assertEquals(listOf("travel"), codes("$prefix-1"))
        assertEquals(listOf("calm"), codes("$prefix-2"))
    }

    @Test
    fun `a caller rollback takes the tags with it`() {
        val one = id()
        tags.replace("article", one, listOf("travel"))
        TransactionTemplate(transactions).executeWithoutResult {
            tags.replace("article", one, listOf("calm"))
            it.setRollbackOnly()
        }
        assertEquals(listOf("travel"), codes(one))
    }

    @Test
    fun `the cursor visits every target once`() {
        val prefix = id()
        val all = List(7) { "$prefix-$it" }
        all.shuffled().forEach { tags.replace("article", it, listOf("music", "calm")) }
        tags.replace("article", "$prefix-x", listOf("calm"))
        val seen = mutableListOf<String>()
        var after: String? = null
        while (true) {
            val page = tags.targets("article", "music", after, 3)
            assertTrue(page.size <= 3)
            if (page.isEmpty()) break
            seen += page
            after = page.last()
        }
        assertEquals(seen.size, seen.toSet().size)
        assertEquals(all, seen.filter { it.startsWith(prefix) })
    }

    @Test
    fun `a code left in the table but not in the list is not shown`() {
        val one = id()
        val before = tags.counts("article").getValue("bright")
        tags.replace("article", one, listOf("bright"))
        jdbc.update("insert into content_tags (kind, target_id, tag, created_at) values ('article', ?, 'retired', current_timestamp)", one)
        assertEquals(listOf("bright"), codes(one))
        assertEquals(before + 1, tags.counts("article")["bright"])
        assertTrue("retired" !in tags.counts("article"))
    }

    @Test
    fun `many targets are read with one statement`() {
        val ids = List(30) { id() }
        ids.forEach { tags.replace("article", it, listOf("travel", "calm")) }
        val opened = AtomicInteger()
        val counting = object : DelegatingDataSource(dataSource) {
            override fun getConnection(): Connection = super.getConnection().also { opened.incrementAndGet() }   // 트랜잭션 밖이라 문장마다 연결 하나
        }
        val store = JdbcTagStore(NamedParameterJdbcTemplate(counting), TransactionTemplate(transactions), dialect)
        assertEquals(ids.associateWith { setOf("travel", "calm") }, store.find("article", ids))
        assertEquals(1, opened.get())
        assertEquals(emptyMap(), store.find("article", emptyList()))
    }

    @Test
    fun `a tag that stays keeps its time`() {
        val one = id()
        val store = JdbcTagStore(NamedParameterJdbcTemplate(dataSource), TransactionTemplate(transactions), dialect)
        val first = Instant.parse("2026-01-02T03:04:05Z")
        store.replace("article", one, listOf("travel", "food"), first)
        store.replace("article", one, listOf("travel", "calm"), first.plusSeconds(60))
        val times = jdbc.query("select tag, created_at from content_tags where kind = 'article' and target_id = ?", { rs, _ -> rs.getString("tag") to dialect.readInstant(rs, "created_at") }, one).toMap()
        assertEquals(mapOf("travel" to first, "calm" to first.plusSeconds(60)), times)
    }
}
