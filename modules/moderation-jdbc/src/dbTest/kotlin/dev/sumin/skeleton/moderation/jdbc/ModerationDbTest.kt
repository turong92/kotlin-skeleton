package dev.sumin.skeleton.moderation.jdbc

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.AccountTombstone
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.moderation.HiddenBy
import dev.sumin.skeleton.moderation.Moderation
import dev.sumin.skeleton.moderation.ModerationStatus
import dev.sumin.skeleton.moderation.ModerationVisibility
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** 두 방언에서 같은 뜻인지 - 문턱 · 신고자당 한 번 · 풀기 뒤 다시 세지 않음 · 되살릴 수 없음 409 · 바뀔 때마다 같은 트랜잭션에 일 한 줄 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [ModerationJdbcTestApplication::class])
class ModerationDbTest {
    @Autowired lateinit var moderation: Moderation
    @Autowired lateinit var visibility: ModerationVisibility
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var tm: PlatformTransactionManager
    @Autowired(required = false) var erasures: List<AccountErasureListener> = emptyList()

    private fun kind() = "post"
    private fun newId() = "t-" + UUID.randomUUID().toString().take(12)

    private fun jobs(id: String): Int =
        jdbc.queryForObject("select count(*) from jobs where job_type = 'moderation.changed' and payload_json like ?", Int::class.java, "%\"$id\"%")!!

    @Test
    fun `the third counted report hides the target automatically and writes one job`() {
        val id = newId()
        assertEquals(ModerationStatus.OPEN, moderation.report(kind(), id, "a", "spam", snapshot = "hello").status)
        assertEquals(ModerationStatus.OPEN, moderation.report(kind(), id, "b", "spam").status)
        assertEquals(1, jobs(id), "the first open report is a change of the open-report set")

        assertEquals(ModerationStatus.HIDDEN, moderation.report(kind(), id, "c", "abuse").status)

        assertEquals(setOf(id), visibility.hidden(kind(), listOf(id, "nope")))
        assertEquals(HiddenBy.AUTO, moderation.find(kind(), id)!!.hiddenBy)
        assertEquals(2, jobs(id), "one for the first report, one for the hide - not one per report")
    }

    @Test
    fun `the same reporter twice counts once`() {
        val id = newId()
        assertTrue(moderation.report(kind(), id, "a", "spam").accepted)
        assertFalse(moderation.report(kind(), id, "a", "spam").accepted)
        moderation.report(kind(), id, "b", "spam")
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)!!.status)
        assertEquals(2, jdbc.queryForObject("select count(*) from moderation_reports where target_id = ?", Int::class.java, id))
    }

    @Test
    fun `erasing an account cuts its id out of its reports but the reports still count`() {
        val id = newId()
        val leaving = "acc_${newId()}"
        moderation.report(kind(), id, leaving, "spam", snapshot = "[note] call me at home\n\n[content]\nthe text")
        moderation.report(kind(), id, "b", "spam", snapshot = "[note] mine\n\n[content]\nthe text")
        val erase = { erasures.forEach { it.erase(ErasureRequest(leaving, AccountTombstone.of(leaving))) } }

        erase()
        // 지운 뒤 아직 살아 있던 토큰으로 또 신고했다 — 다시 지워도 신고자당 한 줄에 걸려 멈추지 않는다
        moderation.report(kind(), id, leaving, "spam", counted = false, snapshot = "[note] again\n\n[content]\nthe text")
        repeat(2) { erase() }

        assertEquals(
            listOf(AccountTombstone.of(leaving) to "[content]\nthe text", "b" to "[note] mine\n\n[content]\nthe text"),
            jdbc.query("select reporter_id, snapshot from moderation_reports where target_id = ? order by id", { rs, _ -> rs.getString(1) to rs.getString(2) }, id),
        )
        assertEquals(ModerationStatus.HIDDEN, moderation.report(kind(), id, "c", "spam").status, "the erased person's report still counts towards the threshold")
    }

    @Test
    fun `reports that are not counted do not hide`() {
        val id = newId()
        repeat(5) { moderation.report(kind(), id, "u$it", "spam", counted = false) }
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)?.status ?: ModerationStatus.OPEN)
    }

    @Test
    fun `the first counted report writes a job even when an uncounted report was already open`() {
        val id = newId()
        moderation.report(kind(), id, "web", "spam", counted = false)
        assertEquals(1, jobs(id), "the first open report")

        moderation.report(kind(), id, "a", "spam")
        assertEquals(2, jobs(id), "the first counted report changes what the app should do even though a report was already open")

        moderation.report(kind(), id, "b", "spam")
        assertEquals(2, jobs(id), "a second counted report changes nothing")
    }

    @Test
    fun `unhide does not count reports from before it again`() {
        val id = newId()
        listOf("a", "b", "c").forEach { moderation.report(kind(), id, it, "spam") }
        assertEquals(ModerationStatus.HIDDEN, moderation.find(kind(), id)!!.status)

        moderation.unhide("op1", kind(), id)
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)!!.status)
        assertEquals(3, jobs(id))

        moderation.report(kind(), id, "d", "spam")
        moderation.report(kind(), id, "e", "spam")
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)!!.status)
        moderation.report(kind(), id, "f", "spam")
        assertEquals(ModerationStatus.HIDDEN, moderation.find(kind(), id)!!.status)
    }

    @Test
    fun `unhide of a non restorable target is a 409 and changes nothing`() {
        val id = newId()
        moderation.hide("op1", kind(), id)
        moderation.setRestorable(kind(), id, false)
        val before = jobs(id)

        val ex = assertFailsWith<ApplicationException> { moderation.unhide("op1", kind(), id) }
        assertEquals("MODERATION.NOT_RESTORABLE", ex.errorCode.code)
        assertEquals(ModerationStatus.HIDDEN, moderation.find(kind(), id)!!.status)
        assertEquals(before, jobs(id))
    }

    @Test
    fun `uphold keeps it hidden by the operator and closes open reports and wipes snapshots`() {
        val id = newId()
        moderation.report(kind(), id, "a", "spam", snapshot = "secret text")
        moderation.uphold("op1", kind(), id)

        assertEquals(HiddenBy.OPERATOR, moderation.find(kind(), id)!!.hiddenBy)
        assertEquals(0, jdbc.queryForObject("select count(*) from moderation_reports where target_id = ? and resolution is null", Int::class.java, id))
        assertNull(jdbc.queryForObject("select snapshot from moderation_reports where target_id = ?", String::class.java, id))
    }

    @Test
    fun `dismiss closes reports and brings an auto hidden target back`() {
        val id = newId()
        listOf("a", "b", "c").forEach { moderation.report(kind(), id, it, "spam") }
        moderation.dismiss("op1", kind(), id)
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)!!.status)
        assertEquals(setOf("DISMISSED"), jdbc.queryForList("select resolution from moderation_reports where target_id = ?", String::class.java, id).toSet())
    }

    @Test
    fun `a rolled back transaction leaves neither the change nor the job`() {
        val id = newId()
        assertFailsWith<IllegalStateException> {
            TransactionTemplate(tm).executeWithoutResult {
                moderation.hide("op1", kind(), id)
                error("boom")
            }
        }
        assertNull(moderation.find(kind(), id))
        assertEquals(0, jobs(id))
        assertEquals(0, jdbc.queryForObject("select count(*) from jobs where payload_json like ?", Int::class.java, "%\"$id\"%"))
    }

    @Test
    fun `dismiss does not bring back a target an operator hid`() {
        val id = newId()
        moderation.hide("op1", kind(), id)
        moderation.report(kind(), id, "a", "spam")
        moderation.dismiss("op1", kind(), id)
        assertEquals(ModerationStatus.HIDDEN, moderation.find(kind(), id)!!.status)
        assertEquals(HiddenBy.OPERATOR, moderation.find(kind(), id)!!.hiddenBy)
    }

    @Test
    fun `dismissing an auto hidden target moves the count start so the old reports do not hide it again`() {
        val id = newId()
        listOf("a", "b", "c").forEach { moderation.report(kind(), id, it, "spam") }
        moderation.dismiss("op1", kind(), id)
        moderation.report(kind(), id, "d", "spam")
        moderation.report(kind(), id, "e", "spam")
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)!!.status)
    }

    @Test
    fun `a dismissal that changes no state still writes one job because the open reports changed`() {
        val id = newId()
        moderation.report(kind(), id, "a", "spam")
        assertEquals(1, jobs(id))
        moderation.report(kind(), id, "b", "spam")
        assertEquals(1, jobs(id), "a second open report is not the first")
        moderation.dismiss("op1", kind(), id)
        assertEquals(ModerationStatus.OPEN, moderation.find(kind(), id)!!.status)
        assertEquals(2, jobs(id))
    }

    @Test
    fun `ids that differ only by case are different targets and different reporters`() {
        val id = newId()
        assertTrue(moderation.report("post", id, "Ann", "spam").accepted)
        assertTrue(moderation.report("post", id.uppercase(), "ann", "spam").accepted)
        assertTrue(moderation.report("post", id, "ann", "spam").accepted)
        assertTrue(moderation.report("post", id, "ANN", "spam").accepted)
        assertEquals(2, jdbc.queryForObject("select count(*) from moderation_targets where lower(target_id) = ?", Int::class.java, id))
    }

    @Test
    fun `a rolled back report leaves no job`() {
        val id = newId()
        assertFailsWith<IllegalStateException> {
            TransactionTemplate(tm).executeWithoutResult {
                moderation.report(kind(), id, "a", "spam")
                error("boom")
            }
        }
        assertEquals(0, jobs(id))
    }

    @Test
    fun `forget removes the target and its reports and writes no job`() {
        val id = newId()
        listOf("a", "b", "c").forEach { moderation.report(kind(), id, it, "spam") }
        val before = jobs(id)
        moderation.forget(kind(), id)
        assertNull(moderation.find(kind(), id))
        assertEquals(0, jdbc.queryForObject("select count(*) from moderation_reports where target_id = ?", Int::class.java, id))
        assertEquals(before, jobs(id))
    }

    @Test
    fun `a report inside an outer transaction sees a duplicate that committed after the outer transaction took its snapshot`() {
        val id = newId()
        moderation.report(kind(), newId(), "x", "spam")
        val outcome = TransactionTemplate(tm).execute {
            moderation.find(kind(), "never-there") // 바깥 트랜잭션의 첫 읽기 - MySQL REPEATABLE READ 의 스냅숏이 여기서 정해진다
            Thread { moderation.report(kind(), id, "a", "spam") }.also { it.start() }.join()
            moderation.report(kind(), id, "a", "spam")
        }!!
        assertFalse(outcome.accepted)
    }

    @Test
    fun `a report inside an outer transaction counts reports that committed after the outer transaction took its snapshot`() {
        val id = newId()
        val outcome = TransactionTemplate(tm).execute {
            moderation.find(kind(), "never-there")
            Thread { moderation.report(kind(), id, "a", "spam"); moderation.report(kind(), id, "b", "spam") }.also { it.start() }.join()
            moderation.report(kind(), id, "c", "spam")
        }!!
        assertEquals(ModerationStatus.HIDDEN, outcome.status)
    }

    @Test
    fun `the queue lists targets with open reports newest first and pages by cursor`() {
        val ids = (1..3).map { newId() }
        ids.forEach { moderation.report("queue-kind", it, "r1", "spam") }
        moderation.report("queue-kind", ids[0], "r2", "abuse")

        val first = moderation.queue(kind = "queue-kind", cursor = null, limit = 2)
        assertEquals(2, first.items.size)
        assertTrue(first.nextCursor != null)
        val second = moderation.queue(kind = "queue-kind", cursor = first.nextCursor, limit = 2)
        assertEquals(1, second.items.size)
        assertNull(second.nextCursor)
        assertEquals(ids.toSet(), (first.items + second.items).map { it.targetId }.toSet())
        val busy = (first.items + second.items).single { it.targetId == ids[0] }
        assertEquals(2, busy.openReports)
        assertEquals(mapOf("spam" to 1L, "abuse" to 1L), busy.reasons)

        for (raw in listOf("+1000000000-12-31T23:59:59Z|k|1", "2026-01-01T00:00:00Z|k|\u0000")) {
            val forged = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())
            kotlin.test.assertFailsWith<dev.sumin.skeleton.common.FieldValidationException> { moderation.queue(kind = null, cursor = forged, limit = 2) }
        }
    }
}
