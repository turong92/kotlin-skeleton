package dev.sumin.skeleton.app.sample.inquiry

import dev.sumin.skeleton.app.sample.cheer.CheerIntegrationBase
import dev.sumin.skeleton.inquiry.InquiryAdminService
import dev.sumin.skeleton.notification.mail.MailMessage
import dev.sumin.skeleton.notification.mail.MailSendResult
import dev.sumin.skeleton.notification.mail.MailSender
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate

/** 답장 메일을 켠 견본 앱 - 운영자가 답하면 진짜 작업 큐(PostgreSQL)를 거쳐 메일이 한 통 나가고, 답이 되돌아가면 나가지 않는다. 메일 서버만 가짜다. */
@TestPropertySource(properties = ["skeleton.inquiry.reply-mail.enabled=true"])
@Import(InquiryReplyMailIntegrationTest.FakeMail::class)
class InquiryReplyMailIntegrationTest : CheerIntegrationBase() {
    /** 광고 게이트가 `MailSender` 빈을 감싸 구체 타입으로는 주입받지 못하므로 기록은 따로 둔다 */
    class Outbox { val sent = CopyOnWriteArrayList<MailMessage>() }

    @TestConfiguration(proxyBeanMethods = false)
    class FakeMail {
        @Bean
        fun outbox() = Outbox()

        @Bean
        fun recordingMailSender(outbox: Outbox): MailSender = object : MailSender {
            override fun send(message: MailMessage): MailSendResult {
                outbox.sent += message
                return MailSendResult(accepted = true)
            }
        }
    }

    @Autowired lateinit var mail: Outbox
    @Autowired lateinit var inquiries: InquiryAdminService
    @Autowired lateinit var transactions: TransactionTemplate

    @BeforeEach
    @AfterEach
    fun wipe() {
        jdbc.sql("delete from inquiries").update()
        mail.sent.clear()
    }

    private fun ask(): Long {
        mvc.post("/api/v1/inquiries") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"kind":"QUESTION","body":"노트를 <b>내려받는</b> 방법이 궁금해요","replyEmail":"asker@example.com","lang":"ko"}"""
        }.andExpect { status { isAccepted() } }
        return jdbc.sql("select max(id) from inquiries").query(Long::class.java).single()
    }

    private fun replyJobs(): List<String> =
        jdbc.sql("select status from jobs where job_type = 'inquiry-reply-mail'").query { rs, _ -> rs.getString("status") }.list()

    @Test
    fun `an operator's reply is mailed once and a second reply sends nothing more`() {
        val id = ask()
        val reply = { mvc.post("/api/v1/admin/inquiries/$id/reply") { header("Authorization", "Bearer $operator"); contentType = MediaType.APPLICATION_JSON; content = """{"body":"설정에서 내려받을 수 있어요"}""" } }
        reply().andExpect { status { isOk() } }
        reply().andExpect { status { isConflict() } }

        val deadline = System.nanoTime() + 15_000_000_000
        while (replyJobs() != listOf("DONE") && System.nanoTime() < deadline) Thread.sleep(50)

        assertEquals(listOf("DONE"), replyJobs())
        val sent = mail.sent.single()
        assertEquals(listOf("asker@example.com"), sent.to)
        assertTrue("설정에서 내려받을 수 있어요" in sent.text)
        // 로그인 없이 온 문의의 원문은 싣지 않는다
        assertTrue("내려받는" !in sent.text && "내려받는</b>" !in sent.html!!)
    }

    @Test
    fun `a reply that is rolled back leaves no job and sends nothing`() {
        val id = ask()
        transactions.executeWithoutResult { tx ->
            inquiries.reply(id, "되돌아갈 답이에요", "operator")
            assertEquals(1, replyJobs().size)
            tx.setRollbackOnly()
        }
        assertEquals(emptyList(), replyJobs())
        assertEquals(emptyList(), mail.sent.toList())
    }
}
