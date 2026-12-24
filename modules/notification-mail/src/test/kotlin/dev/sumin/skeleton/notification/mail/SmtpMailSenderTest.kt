package dev.sumin.skeleton.notification.mail

import jakarta.mail.internet.MimeMessage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mail.javamail.JavaMailSenderImpl

class SmtpMailSenderTest {
    private class RecordingJavaMailSender(private val fail: Boolean = false, private val reason: String = "smtp down") : JavaMailSenderImpl() {
        val sent = mutableListOf<MimeMessage>()
        override fun doSend(mimeMessages: Array<out MimeMessage>, originalMessages: Array<out Any>?) {
            if (fail) throw IllegalStateException(reason)
            sent += mimeMessages
        }
    }

    @Test
    fun `from, to, subject, 본문(text+html) 을 MIME 으로 만들어 보낸다`() {
        val smtp = RecordingJavaMailSender()
        val sender = SmtpMailSender(smtp, "Acme <no-reply@example.com>")

        val result = sender.send(MailMessage(to = listOf("fan@example.com"), subject = "편집 링크", text = "링크: x", html = "<a href='x'>링크</a>"))

        assertTrue(result.accepted)
        val mime = smtp.sent.single().also { it.saveChanges() } // 실제 전송 경로에서 Transport 가 호출하는 단계
        assertEquals("편집 링크", mime.subject)
        assertEquals("fan@example.com", mime.allRecipients.single().toString())
        assertTrue(mime.from.single().toString().contains("no-reply@example.com"))
        assertTrue(mime.contentType.startsWith("multipart/"))
    }

    @Test
    fun `전송 실패는 예외 대신 accepted=false 로 돌려준다`() {
        val sender = SmtpMailSender(RecordingJavaMailSender(fail = true), "no-reply@example.com")
        val result = sender.send(MailMessage(to = listOf("a@b.c"), subject = "s", text = "t"))
        assertFalse(result.accepted)
        assertEquals("smtp down", result.detail)
    }

    @Test
    fun `같은 멱등 키는 같은 Message-ID 로 나가고, 키가 없으면 정하지 않는다`() {
        val smtp = RecordingJavaMailSender()
        val sender = SmtpMailSender(smtp, "Acme <no-reply@example.com>")
        val mail = MailMessage(to = listOf("a@b.co"), subject = "s", text = "t")

        listOf("k1\r\nBcc: x@y.z", "k1\r\nBcc: x@y.z", "k2", null).forEach { sender.send(mail.copy(idempotencyKey = it)) }

        val ids = smtp.sent.map { it.messageID }
        assertEquals(ids[0], ids[1])
        assertTrue(ids[0] != ids[2] && Regex("<[0-9a-f]+@example\\.com>").matches(ids[0]))
        assertEquals(null, ids[3])
    }

    @Test
    fun `전송 실패 로그에 받는 주소가 남지 않는다`() {
        val logger = org.slf4j.LoggerFactory.getLogger(SmtpMailSender::class.java) as ch.qos.logback.classic.Logger
        val lines = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().apply { start() }
        logger.addAppender(lines)
        val asked = listOf("asker@example.com", "홍길동@example.com")   // 가림 규칙은 ASCII 주소만 안다
        try {
            asked.forEach {
                SmtpMailSender(RecordingJavaMailSender(fail = true, reason = "550 <$it> unknown"), "no-reply@example.com")
                    .send(MailMessage(to = listOf(it), subject = "s", text = "t"))
            }
        } finally {
            logger.detachAppender(lines)
        }
        val said = lines.list.map { it.formattedMessage }
        assertEquals(2, said.count { "550" in it })
        assertFalse(said.any { "asker" in it || "홍길동" in it })
    }
}
