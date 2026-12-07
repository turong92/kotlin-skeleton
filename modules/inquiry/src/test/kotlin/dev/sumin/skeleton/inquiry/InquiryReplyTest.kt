package dev.sumin.skeleton.inquiry

import dev.sumin.skeleton.common.time.TimeProvider
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionOperations

/** 운영자의 답 — 문의마다 한 번, 저장하면 DONE, 듣는 쪽이 던지면 그대로 올라가 부르는 쪽 트랜잭션이 되돌린다 */
class InquiryReplyTest {
    private val now = Instant.parse("2026-12-01T00:00:00Z")
    private val repository = InMemoryInquiryRepository()
    private val heard = mutableListOf<Inquiry>()

    private val tx = RecordingTransactions()

    private fun admin(listener: InquiryReplyListener = InquiryReplyListener { heard += it }) =
        InquiryAdminService(repository, TimeProvider { now }, listOf(listener), tx)

    private fun seed() = repository.create(NewInquiry(InquiryKind.QUESTION, "답을 받을 문의입니다", "a@b.co", "acc_1", null, "ko", now.minusSeconds(60))).id

    @Test
    fun `a reply is stored with who and when, marks the inquiry done and is heard once`() {
        val id = seed()
        val replied = admin().reply(id, "  확인했어요, 곧 고칠게요  ", "operator-a")

        assertEquals(InquiryReply("확인했어요, 곧 고칠게요", now, "operator-a"), replied.reply)
        assertEquals(InquiryStatus.DONE, replied.status)
        assertEquals(now, replied.handledAt)
        assertEquals(listOf(replied), heard)
        assertEquals(replied, repository.find(id))
    }

    @Test
    fun `only the first reply is kept - a second one is a conflict and nobody is told again`() {
        val id = seed()
        admin().reply(id, "첫 답", "operator-a")
        assertFailsWith<InquiryAlreadyRepliedException> { admin().reply(id, "둘째 답", "operator-b") }
        assertEquals("첫 답", repository.find(id)!!.reply!!.body)
        assertEquals(1, heard.size)
    }

    @Test
    fun `an empty, too long or NUL-carrying reply is rejected and a missing inquiry is not found`() {
        val id = seed()
        assertFailsWith<InquiryInvalidException> { admin().reply(id, "   ", "op") }
        assertFailsWith<InquiryInvalidException> { admin().reply(id, null, "op") }
        assertFailsWith<InquiryInvalidException> { admin().reply(id, "가".repeat(InquiryAdminService.REPLY_MAX + 1), "op") }
        assertFailsWith<InquiryInvalidException> { admin().reply(id, "a\u0000b", "op") }
        assertFailsWith<InquiryNotFoundException> { admin().reply(999, "답", "op") }
        assertNull(repository.find(id)!!.reply)
    }

    @Test
    fun `the reply and its listeners run in one transaction, and a failing listener rolls it back`() {
        val id = seed()
        var insideWhenHeard = false
        admin { insideWhenHeard = tx.active }.reply(id, "답", "op")
        assertEquals(true, insideWhenHeard)
        assertEquals(listOf(true), tx.committed)

        val other = seed()
        assertFailsWith<IllegalStateException> { admin { error("알림함 실패") }.reply(other, "답", "op") }
        assertEquals(listOf(true, false), tx.committed)
    }

    @Test
    fun `the reply text never reaches toString`() {
        assertEquals("InquiryReply(body=<redacted>, at=$now, by=op)", InquiryReply("비밀 답", now, "op").toString())
    }
}

/** 트랜잭션 경계만 흉내 낸다 — 안쪽 호출은 바깥에 합류한다(REQUIRED). [active] 는 안에서 실행 중인지, [committed] 는 바깥 경계마다 커밋(true)/되돌림(false). 던지면 TransactionTemplate 처럼 되돌린다 */
class RecordingTransactions : TransactionOperations {
    private var depth = 0
    val active get() = depth > 0
    val committed = mutableListOf<Boolean>()

    override fun <T> execute(action: TransactionCallback<T>): T {
        depth++
        try {
            return action.doInTransaction(SimpleTransactionStatus()).also { if (depth == 1) committed += true }
        } catch (ex: RuntimeException) {
            if (depth == 1) committed += false
            throw ex
        } finally {
            depth--
        }
    }
}
