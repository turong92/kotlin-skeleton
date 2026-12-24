package dev.sumin.skeleton.notification.jdbc

import dev.sumin.skeleton.json.JacksonJsonCodec
import dev.sumin.skeleton.notification.InboxEventStats
import dev.sumin.skeleton.notification.NotificationEvent
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/** 묶기 열쇠가 없는 이벤트는 받는 사람 수만큼이 아니라 한 번에 넣고 한 번에 읽는다 - 돌려주는 값은 한 명씩 저장할 때와 같다 */
class NotificationInboxBulkSaveDbTest {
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

    private val dataSource = CountingDataSource(
        DbTestDatabase.dataSource().also {
            Flyway.configure().dataSource(it).locations("classpath:db/migration/${DbTestDatabase.vendor}").load().migrate()
        },
    )
    private val repository = JdbcNotificationInboxRepository(NamedParameterJdbcTemplate(dataSource), JacksonJsonCodec(), DbTestDatabase.dialect)

    private fun event() = NotificationEvent(
        id = UUID.randomUUID().toString(),
        topic = "notice",
        type = "created",
        payload = mapOf("n" to 1),
        createdAt = Instant.parse("2026-12-25T00:00:00.123456Z"),
    )

    private fun statements(block: () -> Unit): Int {
        val before = dataSource.statements.get()
        block()
        return dataSource.statements.get() - before
    }

    @Test
    fun `two hundred recipients take one insert and one select`() {
        val e = event()
        val recipients = (1..200).map { "acc_%03d".format(it) }

        val sent = statements {
            val saved = repository.save(e, recipients.shuffled().toSet())
            assertEquals(recipients, saved.map { it.recipientId }, "받는 사람 순서대로 돌려준다")
            assertEquals(recipients.map { setOf(it) }, saved.map { it.event.recipientIds }, "줄마다 그 사람만")
            assertEquals(setOf(e.copy(recipientIds = emptySet())), saved.map { it.event.copy(recipientIds = emptySet()) }.toSet())
        }

        assertEquals(2, sent)
        assertEquals(InboxEventStats(stored = 200, read = 0), repository.eventStats(e.id))
    }

    @Test
    fun `more recipients than one statement holds are all stored`() {
        val e = event()
        val recipients = (1..1001).map { "acc_%04d".format(it) }

        assertEquals(recipients, repository.save(e, recipients.toSet()).map { it.recipientId })
        assertEquals(InboxEventStats(stored = 1001, read = 0), repository.eventStats(e.id))
    }

    @Test
    fun `saving again keeps the stored rows and adds only the new recipients`() {
        val e = event()
        repository.save(e, setOf("acc_a", "acc_b"))
        val readAt = Instant.parse("2026-12-25T01:00:00Z")
        repository.markRead("acc_a", e.id, readAt)

        val again = repository.save(e.copy(title = "changed"), setOf("acc_c", "acc_b", "acc_a"))

        assertEquals(listOf("acc_a" to readAt, "acc_b" to null, "acc_c" to null), again.map { it.recipientId to it.readAt })
        assertNull(again.first().event.title, "이미 있는 줄은 고치지 않는다")
        assertEquals(InboxEventStats(stored = 3, read = 1), repository.eventStats(e.id))
    }

    @Test
    fun `blank ids are dropped and ids equal after trimming come back once each`() {
        val e = event()
        assertEquals(listOf("acc_a", "acc_a", "acc_b"), repository.save(e, setOf(" acc_b", "acc_a ", "acc_a", " ", "")).map { it.recipientId })
        assertEquals(InboxEventStats(stored = 2, read = 0), repository.eventStats(e.id))
        assertEquals(emptyList(), repository.save(event(), setOf(" ")))
        assertEquals(emptyList(), repository.save(event(), emptySet()))
    }

    @Test
    fun `ids that differ only in case follow the collation of the database, and both get a record`() {
        val e = event()
        val saved = repository.save(e, setOf("acc_x", "ACC_X")).map { it.recipientId }
        // MySQL 기본 정렬은 대소문자를 같게 본다 - 한 줄을 둘 다에게 돌려준다. PostgreSQL 은 두 줄
        assertEquals(if (DbTestDatabase.vendor == "mysql") listOf("ACC_X", "ACC_X") else listOf("ACC_X", "acc_x"), saved)
    }
}
