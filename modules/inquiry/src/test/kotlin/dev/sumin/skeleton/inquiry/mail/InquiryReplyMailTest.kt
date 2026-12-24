package dev.sumin.skeleton.inquiry.mail

import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.inquiry.Inquiry
import dev.sumin.skeleton.inquiry.InquiryAdminService
import dev.sumin.skeleton.inquiry.InquiryAutoConfiguration
import dev.sumin.skeleton.inquiry.InquiryKind
import dev.sumin.skeleton.inquiry.InquiryReplyListener
import dev.sumin.skeleton.inquiry.InquiryRepository
import dev.sumin.skeleton.inquiry.NewInquiry
import dev.sumin.skeleton.jobqueue.jdbc.Job
import dev.sumin.skeleton.jobqueue.jdbc.JobHandler
import dev.sumin.skeleton.jobqueue.jdbc.JobQueue
import dev.sumin.skeleton.jobqueue.jdbc.JobStatus
import dev.sumin.skeleton.jobqueue.jdbc.PermanentJobFailureException
import dev.sumin.skeleton.notification.mail.MailMessage
import dev.sumin.skeleton.notification.mail.MailSendResult
import dev.sumin.skeleton.notification.mail.MailSender
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/** 답장 메일 — 켰고 메일 · 작업 큐가 다 있을 때만. 작업에는 문의 번호만 싣고, 보낼 때 저장소에서 다시 읽는다 */
class InquiryReplyMailTest {
    private val now = Instant.parse("2026-12-01T00:00:00Z")
    private val queued = mutableListOf<Pair<String, String>>()
    private val sent = mutableListOf<MailMessage>()
    private var answer: () -> MailSendResult = { MailSendResult(accepted = true) }

    private val queue = object : JobQueue {
        override fun enqueue(type: String, payloadJson: String, runAt: Instant?, maxAttempts: Int?): Long {
            queued += type to payloadJson
            return queued.size.toLong()
        }
    }
    private val sender = MailSender { sent += it; answer() }

    private val base = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(InquiryAutoConfiguration::class.java, InquiryReplyMailAutoConfiguration::class.java))
        .withBean(TimeProvider::class.java, { TimeProvider { now } })
    private val on = base.withPropertyValues("skeleton.inquiry.reply-mail.enabled=true")
    private val full = on.withBean(JobQueue::class.java, { queue }).withBean(MailSender::class.java, { sender })

    private fun AssertableApplicationContext.repository() = getBean(InquiryRepository::class.java)

    private fun AssertableApplicationContext.ask(body: String = "내려받는 방법이 궁금해요", email: String? = "asker@example.com", lang: String = "ko", account: String? = null): Long =
        repository().create(NewInquiry(InquiryKind.QUESTION, body, email, account, null, lang, now.minusSeconds(60))).id

    private fun AssertableApplicationContext.reply(id: Long, body: String = "설정에서 받을 수 있어요") = getBean(InquiryAdminService::class.java).reply(id, body, "op")

    private fun AssertableApplicationContext.work(payload: String = queued.last().second) =
        getBean("inquiryReplyMailJobHandler", JobHandler::class.java)
            .handle(Job(1, InquiryReplyMailJobHandler.TYPE, payload, JobStatus.RUNNING, 1, 10, now, null, null, null, now, now))

    @Test
    fun `off by default - a reply is only stored`() {
        base.withBean(JobQueue::class.java, { queue }).withBean(MailSender::class.java, { sender }).run { ctx ->
            assertNull(ctx.startupFailure)
            assertTrue(ctx.getBeansOfType(InquiryReplyListener::class.java).isEmpty())
            ctx.reply(ctx.ask())
        }
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `turned on without a mail sender or a job queue the app does not start, and says what is missing`() {
        listOf(on.withBean(JobQueue::class.java, { queue }), on.withBean(MailSender::class.java, { sender })).forEach { runner ->
            runner.run { ctx ->
                val said = checkNotNull(ctx.startupFailure).stackTraceToString()
                assertTrue("skeleton.inquiry.reply-mail.enabled" in said && "notification-mail" in said && "job-queue-jdbc" in said)
            }
        }
    }

    @Test
    fun `a reply queues one job that carries only the number, and the job sends the question and the answer`() {
        full.run { ctx ->
            val id = ctx.ask(account = "acc_1")
            ctx.reply(id)
            assertEquals(listOf(InquiryReplyMailJobHandler.TYPE to """{"inquiryId":$id}"""), queued)
            assertTrue(sent.isEmpty())

            ctx.work()
            val mail = sent.single()
            assertEquals(listOf("asker@example.com"), mail.to)
            assertTrue("내려받는 방법이 궁금해요" in mail.text && "설정에서 받을 수 있어요" in mail.text)
            // 다시 도는 같은 작업은 같은 키로 나간다 — 받는 쪽이 한 통으로 접을 수 있다
            ctx.work()
            assertEquals(1, sent.map { checkNotNull(it.idempotencyKey) }.distinct().size)
        }
    }

    @Test
    fun `no address means no job, and a deleted, unanswered or erased inquiry is not sent`() {
        full.run { ctx ->
            ctx.reply(ctx.ask(email = null))
            assertTrue(queued.isEmpty())

            ctx.work("""{"inquiryId":999}""")
            ctx.work("""{"inquiryId":${ctx.ask()}}""")

            val erased = ctx.ask(account = "acc_1")
            ctx.reply(erased)
            ctx.getBeansOfType(AccountErasureListener::class.java).values.single().erase(ErasureRequest("acc_1", "gone"))
            ctx.work()
            assertNull(ctx.repository().find(erased)!!.replyEmail)
            assertTrue(sent.isEmpty())
        }
    }

    @Test
    fun `erasing an account forgets the reply address also while the feature is off`() {
        base.run { ctx ->
            val id = ctx.ask(account = "acc_1")
            ctx.getBeansOfType(AccountErasureListener::class.java).values.single().erase(ErasureRequest("acc_1", "gone"))
            assertNull(ctx.repository().find(id)!!.replyEmail)
        }
    }

    @Test
    fun `a refused or failing send throws for a retry, and the message never carries the address or the text`() {
        full.run { ctx ->
            ctx.reply(ctx.ask())
            listOf<() -> MailSendResult>(
                { MailSendResult(accepted = false, detail = "550 <asker@example.com> unknown") },
                { error("bad address asker@example.com") },
            ).forEach {
                answer = it
                val thrown = assertFailsWith<IllegalStateException> { ctx.work() }
                assertFalse("asker" in thrown.stackTraceToString() || "내려받는" in thrown.stackTraceToString())
            }
            assertFailsWith<PermanentJobFailureException> { ctx.work("""{"other":1}""") }
        }
    }

    @Test
    fun `user text is escaped in html and never reaches the subject`() {
        full.run { ctx ->
            ctx.reply(ctx.ask(body = "<img src=x onerror=alert(1)>\r\nBcc: victim@example.com", account = "acc_1"), "a < b & c\n<script>x</script>")
            ctx.work()
            val mail = sent.single()
            val html = checkNotNull(mail.html)
            assertFalse("<img" in html || "<script" in html)
            assertTrue("&lt;img src=x" in html && "a &lt; b &amp; c" in html)
            assertFalse("Bcc" in mail.subject || "img" in mail.subject)
        }
    }

    @Test
    fun `a question sent without signing in is not quoted - the address may be somebody else's`() {
        full.run { ctx ->
            ctx.reply(ctx.ask(body = "계정이 위험해요 https://evil.example")); ctx.work()
            val mail = sent.single()
            assertTrue("설정에서 받을 수 있어요" in mail.text && "설정에서 받을 수 있어요" in mail.html!!)
            assertFalse("evil.example" in mail.text || "evil.example" in mail.html!!)
        }
    }

    @Test
    fun `an address the mail library cannot read is not tried again`() {
        class AddressException : Exception("bad a,b@example.com")
        full.run { ctx ->
            ctx.reply(ctx.ask(email = "a,b@example.com"))
            answer = { throw AddressException() }
            val thrown = assertFailsWith<PermanentJobFailureException> { ctx.work() }
            assertFalse("a,b" in thrown.stackTraceToString())
        }
    }

    @Test
    fun `the words follow the inquiry's language and fall back to the default`() {
        full.run { ctx ->
            listOf("ko", "en", "ja").forEach { ctx.reply(ctx.ask(lang = it)); ctx.work() }
            assertEquals(listOf(true, false, false), sent.map { "답변" in it.subject })
        }
        sent.clear()
        full.withPropertyValues("skeleton.inquiry.reply-mail.default-locale=ko").run { ctx ->
            ctx.reply(ctx.ask(lang = "ja")); ctx.work()
            assertTrue("답변" in sent.single().subject)
        }
    }

    @Test
    fun `an app's own words replace the built-in ones, and a line break in its subject becomes a space`() {
        full.withBean(InquiryReplyMails::class.java, { InquiryReplyMails { _: Inquiry -> InquiryReplyMail("한 줄\r\n두 줄", "본문", null) } }).run { ctx ->
            ctx.reply(ctx.ask()); ctx.work()
            assertEquals("한 줄 두 줄" to "본문", sent.single().let { it.subject to it.text })
        }
    }
}
