package dev.sumin.skeleton.ai.usage

import dev.sumin.skeleton.ai.AiCall
import dev.sumin.skeleton.ai.AiClient
import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiPart
import dev.sumin.skeleton.ai.AiProvider
import dev.sumin.skeleton.ai.AiRequest
import dev.sumin.skeleton.ai.AiResult
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.AbstractDataSource
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@SpringBootConfiguration
@EnableAutoConfiguration
class AiUsageTestApplication {
    /** 답을 받지 못하는 가짜 공급자 — 실제 AI 는 부르지 않는다 */
    @Bean
    fun silent(): AiProvider = object : AiProvider {
        override val id = "fake"
        override val configured = true
        override val model = "m-set"
        override fun answer(request: AiRequest): AiResult = AiResult.Failure(AiFailureKind.TIMEOUT)
    }
}

/** 두 방언에서 같은 뜻인지. 시험마다 다른 날을 써서 서로의 수를 보지 않는다 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [AiUsageTestApplication::class], properties = ["skeleton.ai-usage.daily-calls=1"])
class AiUsageDbTest {
    @Autowired lateinit var client: AiClient
    @Autowired lateinit var stored: AiUsage
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var transactions: PlatformTransactionManager
    @Autowired lateinit var dialect: SqlDialect

    private val seoul = ZoneId.of("Asia/Seoul")
    private val day = LocalDate.of(2030, 1, 1).plusDays(days.getAndIncrement() * 10L)
    private var now: Instant = day.atTime(12, 0).atZone(seoul).toInstant()

    private fun usage(calls: Long? = null, tokens: Long? = null, vararg purposes: AiUsageProperties.Purpose) =
        JdbcAiUsage(jdbc, transactions, dialect, AiUsageProperties("", calls, tokens, purposes.toList()), seoul, TimeProvider { now })

    private fun request(purpose: String) = AiRequest(purpose, "s", listOf(AiPart.Text("t")), mapOf("type" to "object"), 10)

    private fun JdbcAiUsage.allows(purpose: String = "translate") = allows(request(purpose), "fake", "m-1")

    private fun call(purpose: String = "translate", tokens: AiTokens = AiTokens(10, 5), model: String = "m-1", took: Duration = Duration.ZERO, connected: Boolean = true) =
        AiCall(purpose, "fake", model, tokens, 10, null, connected, took)

    @Test
    fun `an app that only sets a number is stopped and its calls are on record`() {
        assertEquals(AiFailureKind.TIMEOUT, assertIs<AiResult.Failure>(client.answer(request("translate"))).kind)
        assertEquals(AiFailureKind.LIMITED, assertIs<AiResult.Failure>(client.answer(request("translate"))).kind, "보냈다가 실패한 호출도 한 번이다")
        val today = LocalDate.now(seoul)
        assertEquals(listOf(AiUsageSum("translate", "fake", "m-set", 1, 1, 0, 0)), stored.between(today.minusDays(1), today))
    }

    @Test
    fun `many servers at once never go over the total or the purpose limit`() {
        val usage = usage(calls = 10, purposes = arrayOf(AiUsageProperties.Purpose("reply", dailyCalls = 3)))
        val start = CyclicBarrier(8)
        val pool = Executors.newFixedThreadPool(8)
        val allowed = try {
            pool.invokeAll(
                List(8) { n ->
                    Callable {
                        start.await()
                        val purpose = if (n % 2 == 0) "reply" else "translate"
                        purpose to (1..8).count { usage.allows(purpose) }
                    }
                },
            ).map { it.get() }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(10, allowed.values.sum(), allowed.toString())
        assertTrue(allowed.getValue("reply") <= 3, allowed.toString())
        // 막힌 호출은 세지 않았다 — 한도를 하나 올리면 딱 하나 더 나간다
        val raised = usage(calls = 11)
        assertEquals(listOf(true, false), List(2) { raised.allows() })
    }

    @Test
    fun `a purpose over its own limit leaves the total and the others alone`() {
        val usage = usage(calls = 2, purposes = arrayOf(AiUsageProperties.Purpose("reply", dailyCalls = 0)))
        assertEquals(listOf(false, false, false), List(3) { usage.allows("reply") })
        assertEquals(listOf(true, true, false), List(3) { usage.allows() })
    }

    @Test
    fun `spent tokens stop the next call in total and per purpose`() {
        val usage = usage(tokens = 40, purposes = arrayOf(AiUsageProperties.Purpose("reply", dailyTokens = 15)))
        assertTrue(usage.allows("reply"))
        usage.onCall(call("reply"))
        assertFalse(usage.allows("reply"), "15 를 다 썼다")
        assertTrue(usage.allows())
        usage.onCall(call(tokens = AiTokens(100, 1)))   // 한 번은 넘칠 수 있다
        assertFalse(usage.allows())
        assertFalse(usage(tokens = 0).allows(), "0 은 막음")
    }

    @Test
    fun `the count starts over at midnight of the zone and a call belongs to the day it was sent`() {
        val usage = usage(calls = 1)
        now = day.plusDays(1).atStartOfDay(seoul).toInstant().minusSeconds(1)
        assertEquals(listOf(true, false), List(2) { usage.allows() })
        now = now.plusSeconds(2)
        usage.onCall(call(took = Duration.ofSeconds(2)))
        assertEquals(listOf(true, false), List(2) { usage.allows() })
        assertEquals(1, usage.between(day, day).single().calls)
        assertEquals(emptyList(), usage.between(day.plusDays(1), day.plusDays(1)))
    }

    @Test
    fun `a call that never reached the provider does not use up the day it was counted on`() {
        val usage = usage(calls = 1, purposes = arrayOf(AiUsageProperties.Purpose("reply", dailyCalls = 1)))
        now = day.plusDays(1).atStartOfDay(seoul).toInstant().minusMillis(1)
        repeat(3) {
            assertTrue(usage.allows("reply"), "닿지 못한 호출은 한도를 먹지 않는다")
            now = now.plusMillis(2)   // 끝날 때는 다음 날이다
            usage.onCall(call("reply", AiTokens.NONE, connected = false))
            now = now.minusMillis(2)
        }
        assertEquals(listOf(true, false), List(2) { usage.allows("reply") })
        assertEquals(AiUsageSum("reply", "fake", "m-1", 3, 0, 0, 0), usage.between(day, day.plusDays(1)).single())
    }

    @Test
    fun `usage adds up by purpose, provider and model and unknown tokens are counted apart`() {
        val usage = usage()
        usage.onCall(call())
        usage.onCall(call(tokens = AiTokens.NONE))
        usage.onCall(call(model = "M-1"))
        now = now.plus(Duration.ofDays(1))
        usage.onCall(call())
        val long = "m".repeat(300)
        usage.onCall(call("reply", model = long))

        assertEquals(
            setOf(
                AiUsageSum("translate", "fake", "m-1", 3, 1, 20, 10),
                AiUsageSum("translate", "fake", "M-1", 1, 0, 10, 5),
                AiUsageSum("reply", "fake", long.take(128), 1, 0, 10, 5),
            ),
            usage.between(day, day.plusDays(1)).toSet(),
        )
        assertEquals(2, usage.between(day, day).single { it.model == "m-1" }.calls)
        assertFailsWith<IllegalArgumentException> { usage.between(day, day.minusDays(1)) }
    }

    @Test
    fun `a caller's rollback does not give the money back`() {
        val usage = usage(calls = 1)
        TransactionTemplate(transactions).execute { status ->
            assertTrue(usage.allows())
            usage.onCall(call())
            status.setRollbackOnly()
        }
        assertFalse(usage.allows())
        assertEquals(15, usage.between(day, day).single().let { it.inputTokens + it.outputTokens })
    }

    @Test
    fun `with the database down a limited app does not send and an unlimited one does`() {
        val down = object : AbstractDataSource() {
            override fun getConnection(): Connection = throw SQLException("down")
            override fun getConnection(username: String?, password: String?): Connection = connection
        }
        fun broken(properties: AiUsageProperties) =
            JdbcAiUsage(JdbcClient.create(down), DataSourceTransactionManager(down), dialect, properties, seoul, TimeProvider { now })

        assertTrue(broken(AiUsageProperties()).allows())
        // 던져야 AiClient 가 «한도를 다 썼다»가 아니라 INTERNAL 로 끝낸다
        assertFailsWith<Exception> { broken(AiUsageProperties(dailyTokens = 100)).allows() }
        val onlyOne = AiUsageProperties(purposes = listOf(AiUsageProperties.Purpose("reply", dailyCalls = 1)))
        assertFailsWith<Exception> { broken(onlyOne).allows("reply") }
    }

    private companion object {
        val days = AtomicInteger()
    }
}
