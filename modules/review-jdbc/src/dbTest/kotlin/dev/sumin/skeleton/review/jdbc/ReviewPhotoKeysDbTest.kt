package dev.sumin.skeleton.review.jdbc

import dev.sumin.skeleton.common.author.AuthorDirectory
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import dev.sumin.skeleton.review.ReviewPolicy
import dev.sumin.skeleton.review.ReviewProperties
import dev.sumin.skeleton.review.ReviewReader
import dev.sumin.skeleton.review.ReviewTargetRules
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.PlatformTransactionManager

/** 내 리뷰 목록은 사진이 몇 장이든 사진 키를 한 문장으로 읽는다 */
@Import(DbTestcontainers::class, AllowPhotosPolicy::class)
@SpringBootTest(classes = [ReviewJdbcTestApplication::class], properties = ["skeleton.review.target-types=product", "skeleton.review.max-photos=3"])
class ReviewPhotoKeysDbTest : ReviewModerationDbBase() {
    /** 보낸 SQL 문장 수를 센다 */
    private class CountingDataSource(private val delegate: DataSource) : DataSource by delegate {
        val statements = AtomicInteger()

        override fun getConnection(): Connection {
            val connection = delegate.connection
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                if (method.name in setOf("prepareStatement", "createStatement", "prepareCall")) statements.incrementAndGet()
                try {
                    method.invoke(connection, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            } as Connection
        }
    }

    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var transactionManager: PlatformTransactionManager
    @Autowired lateinit var dialect: SqlDialect
    @Autowired lateinit var properties: ReviewProperties

    @Test
    fun `the photo keys of a page of my reviews take one statement and keep their order`() {
        val me = account(1)
        val three = write(me, target("three"), photos = listOf("c-$seq", "a-$seq", "b-$seq"))
        val none = write(me, target("none"))
        val one = write(me, target("one"), photos = listOf("d-$seq"))
        write(account(2), target("three"), photos = listOf("other-$seq"))
        val counting = CountingDataSource(dataSource)
        val counted = ReviewReader(
            JdbcReviewStore(NamedParameterJdbcTemplate(counting), transactionManager, dialect),
            properties,
            ReviewTargetRules(properties) { null },
            { object : ReviewPolicy {} },
            { AuthorDirectory { _, _ -> emptyMap() } },
        )

        val lines = counted.mine(me, null, 10).values

        assertEquals(
            mapOf(three.id to listOf("c-$seq", "a-$seq", "b-$seq"), none.id to null, one.id to listOf("d-$seq")),
            lines.associate { it.review.id to it.photoKeys },
        )
        assertEquals(4, counting.statements.get(), "줄 · 답글 · 도움돼요 · 사진 키 하나씩")

        // 남의 줄에는 키가 없고, 사진 있는 내 줄이 없으면 사진 문장을 보내지 않는다
        counting.statements.set(0)
        assertNull(counted.one(account(3), three.id)!!.photoKeys)
        assertNull(counted.one(me, none.id)!!.photoKeys)
        assertEquals(6, counting.statements.get(), "줄 · 답글 · 도움돼요만 두 번")
    }
}
