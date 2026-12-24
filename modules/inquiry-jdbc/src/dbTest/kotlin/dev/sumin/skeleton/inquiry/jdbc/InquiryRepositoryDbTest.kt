package dev.sumin.skeleton.inquiry.jdbc

import dev.sumin.skeleton.inquiry.InquiryAdminReader
import dev.sumin.skeleton.inquiry.InquiryFilter
import dev.sumin.skeleton.inquiry.InquiryKind
import dev.sumin.skeleton.inquiry.InquiryReply
import dev.sumin.skeleton.inquiry.InquiryRepository
import dev.sumin.skeleton.inquiry.InquiryStatus
import dev.sumin.skeleton.inquiry.NewInquiry
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

/** 모듈 마이그레이션(Flyway)을 깔고 두 방언에서 저장 · 목록 · 처리 표시 · 계정 끊기가 같은 뜻인지 - JDBC 저장소가 메모리 대신 서는 것도 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [InquiryJdbcTestApplication::class])
class InquiryRepositoryDbTest {
    @Autowired lateinit var repository: InquiryRepository
    @Autowired lateinit var reader: InquiryAdminReader

    private val at = Instant.parse("2026-11-01T00:00:00.123456Z")

    private fun new(body: String, account: String? = null, at: Instant = this.at) =
        NewInquiry(InquiryKind.FEATURE, body, "a@b.co", account, "screen:home", "ko", at)

    @Test
    fun `the jdbc repository replaces the in-memory fallback`() {
        assertIs<JdbcInquiryRepository>(repository)
    }

    @Test
    fun `stores and reads back every column`() {
        val saved = repository.create(new("저장 시험 문의입니다", "acc_1"))
        assertEquals(saved, repository.find(saved.id))
        assertEquals(InquiryKind.FEATURE, saved.kind)
        assertEquals(InquiryStatus.NEW, saved.status)
        assertEquals("acc_1", saved.accountId)
        assertEquals("screen:home", saved.context)
        assertEquals(at, saved.createdAt)
        assertNull(saved.handledAt)
    }

    @Test
    fun `lists newest first with a status filter`() {
        val older = repository.create(new("오래된 문의 시험입니다", at = at.minusSeconds(60)))
        val newer = repository.create(new("새 문의 시험입니다", at = at))
        repository.setStatus(older.id, InquiryStatus.DONE, at)
        val all = repository.list(null, 100).filter { it.id in setOf(older.id, newer.id) }
        assertEquals(listOf(newer.id, older.id), all.map { it.id })
        assertEquals(true, repository.list(InquiryStatus.DONE, 100).any { it.id == older.id })
        assertEquals(false, repository.list(InquiryStatus.NEW, 100).any { it.id == older.id })
    }

    @Test
    fun `done stamps the handled time and new clears it`() {
        val saved = repository.create(new("처리 시험 문의입니다"))
        val done = repository.setStatus(saved.id, InquiryStatus.DONE, at.plusSeconds(5))!!
        assertEquals(at.plusSeconds(5), done.handledAt)
        assertNull(repository.setStatus(saved.id, InquiryStatus.NEW, at)!!.handledAt)
        assertNull(repository.setStatus(-1, InquiryStatus.DONE, at))
    }

    @Test
    fun `deleting handled inquiries before a cutoff keeps unhandled and recent ones and is idempotent`() {
        val longAgo = Instant.parse("2001-01-01T00:00:00Z")
        val cutoff = Instant.parse("2002-01-01T00:00:00Z")
        val old = repository.create(new("보관 기한 지난 문의입니다", at = longAgo)).also { repository.setStatus(it.id, InquiryStatus.DONE, longAgo) }
        val unhandled = repository.create(new("처리 전 오래된 문의입니다", at = longAgo))
        val recent = repository.create(new("최근 처리한 문의입니다")).also { repository.setStatus(it.id, InquiryStatus.DONE, at) }
        assertEquals(1, repository.deleteHandledBefore(cutoff))
        assertEquals(0, repository.deleteHandledBefore(cutoff))
        assertNull(repository.find(old.id))
        assertEquals(unhandled.id, repository.find(unhandled.id)!!.id)
        assertEquals(recent.id, repository.find(recent.id)!!.id)
    }

    @Test
    fun `reply is stored once, marks done with the reply time and the second one changes nothing`() {
        val saved = repository.create(new("답 시험 문의입니다 하나"))
        val first = InquiryReply("첫 답입니다", at.plusSeconds(9), "op-a")
        val replied = repository.reply(saved.id, first)!!
        assertEquals(first, replied.reply)
        assertEquals(InquiryStatus.DONE, replied.status)
        assertEquals(first.at, replied.handledAt)
        assertEquals(replied, repository.find(saved.id))

        assertNull(repository.reply(saved.id, InquiryReply("둘째 답", at.plusSeconds(20), "op-b")))
        assertEquals(first, repository.find(saved.id)!!.reply)
        assertNull(repository.reply(-1, first))
    }

    @Test
    fun `the admin reader pages newest first, filters by status kind and replied, and gets one`() {
        val tag = "리더 시험 ${System.nanoTime()}"
        val a = repository.create(new("$tag 하나", at = at.minusSeconds(30)))
        val b = repository.create(new("$tag 둘", at = at.minusSeconds(20)))
        val c = repository.create(NewInquiry(InquiryKind.BUG, "$tag 셋", null, null, null, "ko", at.minusSeconds(10)))
        repository.reply(a.id, InquiryReply("답", at, "op"))
        val mine = setOf(a.id, b.id, c.id)

        val all = reader.page(InquiryFilter(), 0, 200)
        assertEquals(listOf(c.id, b.id, a.id), all.items.map { it.id }.filter { it in mine })
        assertEquals(true, all.total >= 3)
        assertEquals(0, all.page)

        fun ids(f: InquiryFilter) = reader.page(f, 0, 200).items.map { it.id }.filter { it in mine }
        assertEquals(listOf(a.id), ids(InquiryFilter(status = InquiryStatus.DONE)))
        assertEquals(listOf(c.id), ids(InquiryFilter(kind = InquiryKind.BUG)))
        assertEquals(listOf(a.id), ids(InquiryFilter(replied = true)))
        assertEquals(listOf(c.id, b.id), ids(InquiryFilter(replied = false)))

        val firstPage = reader.page(InquiryFilter(kind = InquiryKind.BUG), 0, 1)
        assertEquals(1, firstPage.items.size)
        assertEquals(firstPage.total, reader.page(InquiryFilter(kind = InquiryKind.BUG), 1, 1).total)
        assertEquals(a.id, reader.get(a.id)!!.id)
        assertEquals("답", reader.get(a.id)!!.reply!!.body)
        assertNull(reader.get(-1))
    }

    @Test
    fun `forgetting the reply address clears only that account's rows and keeps the text`() {
        val acc = "acc_forget_${System.nanoTime()}"
        val mine = repository.create(new("주소 비우기 시험 문의입니다", acc))
        val other = repository.create(new("다른 사람의 문의입니다", "$acc-other"))
        assertEquals(1, repository.forgetReplyEmail(acc))
        assertEquals(0, repository.forgetReplyEmail(acc))
        assertEquals(mine.copy(replyEmail = null), repository.find(mine.id))
        assertEquals("a@b.co", repository.find(other.id)!!.replyEmail)
    }

    @Test
    fun `detaching an account keeps the row and is idempotent`() {
        val acc = "acc_detach_${System.nanoTime()}"
        val saved = repository.create(new("계정 끊기 시험 문의입니다", acc))
        assertEquals(1, repository.detachAccount(acc))
        assertEquals(0, repository.detachAccount(acc))
        assertNull(repository.find(saved.id)!!.accountId)
        assertEquals("계정 끊기 시험 문의입니다", repository.find(saved.id)!!.body)
    }
}
