package dev.sumin.skeleton.notification.mail

import dev.sumin.skeleton.common.logging.LogMasker
import jakarta.mail.internet.InternetAddress
import java.security.MessageDigest
import java.util.HexFormat
import org.slf4j.LoggerFactory
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper

/** [from] 은 보낼 때마다 읽는다 — 프로젝트 모드에서는 지금 프로젝트의 발신자 */
class SmtpMailSender(
    private val javaMailSender: JavaMailSender,
    private val from: () -> String,
) : MailSender {
    constructor(javaMailSender: JavaMailSender, from: String) : this(javaMailSender, { from })

    private val log = LoggerFactory.getLogger(javaClass)

    override fun send(message: MailMessage): MailSendResult {
        val mime = javaMailSender.createMimeMessage()
        val helper = MimeMessageHelper(mime, message.html != null, "UTF-8")
        helper.setFrom(from())
        helper.setTo(message.to.toTypedArray())
        helper.setSubject(message.subject)
        message.replyTo?.let(helper::setReplyTo)
        if (message.html != null) helper.setText(message.text, message.html) else helper.setText(message.text, false)
        // JavaMailSenderImpl 은 미리 적은 Message-ID 를 그대로 둔다
        message.idempotencyKey?.let { mime.setHeader("Message-ID", messageId(it, from())) }
        return try {
            javaMailSender.send(mime)
            MailSendResult(accepted = true)
        } catch (ex: Exception) {
            // 비밀번호·본문은 로그에 남기지 않는다 (수신자 수와 제목만). 메일 서버의 거절 문장에는 받는 주소가 들어 있곤 해서 가린다
            log.warn("Mail send failed: recipients={} subject='{}' error={}", message.to.size, message.subject, ex.message?.let { masked(it, message.to) })
            MailSendResult(accepted = false, detail = ex.message)
        }
    }

    private companion object {
        val MASKER = LogMasker(maskEmails = true)

        /** 가림 규칙은 ASCII 주소만 안다 — 이번에 보낸 주소는 글자 그대로도 지운다 */
        fun masked(text: String, recipients: List<String>): String =
            MASKER.mask(recipients.filter { it.isNotBlank() }.fold(text) { left, to -> left.replace(to, "<recipient>", ignoreCase = true) })

        fun messageId(key: String, from: String): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16)
            return "<${HexFormat.of().formatHex(hash.toByteArray())}@${InternetAddress(from).address.substringAfterLast('@')}>"
        }
    }
}
