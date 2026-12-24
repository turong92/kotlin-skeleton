package dev.sumin.skeleton.inquiry.mail

import dev.sumin.skeleton.inquiry.InquiryAutoConfiguration
import dev.sumin.skeleton.inquiry.InquiryProperties
import dev.sumin.skeleton.inquiry.InquiryReplyListener
import dev.sumin.skeleton.inquiry.InquiryRepository
import dev.sumin.skeleton.jobqueue.jdbc.Job
import dev.sumin.skeleton.jobqueue.jdbc.JobHandler
import dev.sumin.skeleton.jobqueue.jdbc.JobQueue
import dev.sumin.skeleton.jobqueue.jdbc.PermanentJobFailureException
import dev.sumin.skeleton.notification.mail.MailMessage
import dev.sumin.skeleton.notification.mail.MailSender
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

/**
 * 답장 메일 한 통을 보내는 작업 `inquiry-reply-mail`. 작업에는 **문의 번호만** 싣고 보낼 때 저장소에서 다시 읽는다 — `jobs` 표에 이메일 · 본문이 남지 않고,
 * 그 사이 지워졌거나(보관 기한) 답장 주소가 비워진(탈퇴) 문의는 보내지 않는다.
 * 작업 큐는 적어도 한 번이라 "메일 서버가 받은 뒤 완료를 적기 전에 죽으면" 같은 메일이 한 번 더 나갈 수 있다 — 그때도 멱등 키(문의 번호 + 답 시각)가 같다.
 * 예외 문장은 로그와 `jobs.last_error` 에 남으므로 주소 · 본문 · 원래 예외를 싣지 않는다.
 */
class InquiryReplyMailJobHandler(
    private val repository: InquiryRepository,
    private val mails: InquiryReplyMails,
    private val sender: MailSender,
) : JobHandler {
    override val type: String = TYPE

    override fun handle(job: Job) {
        val id = inquiryId(job.payloadJson) ?: throw PermanentJobFailureException("inquiry reply mail job has no inquiry id")
        val inquiry = repository.find(id) ?: return
        val to = inquiry.replyEmail ?: return
        val reply = inquiry.reply ?: return
        val failure = try {
            val mail = mails.render(inquiry)
            val message = MailMessage(
                to = listOf(to), subject = mail.subject.replace(LINE_BREAKS, " "), text = mail.text, html = mail.html,
                idempotencyKey = "$TYPE:$id:${reply.at.toEpochMilli()}",
            )
            if (sender.send(message).accepted) null else "refused"
        } catch (e: Exception) {
            val cause = e.javaClass.simpleName
            // 주소로 읽히지 않는 글자는 다시 보내도 같다. jakarta.mail 은 이 모듈의 클래스패스에 없어 이름으로 본다
            if (cause == "AddressException") throw PermanentJobFailureException("inquiry reply mail has an address nobody can read - the asker's, or skeleton.notification-mail.from: inquiry=$id")
            cause
        }
        check(failure == null) { "inquiry reply mail was not accepted: inquiry=$id cause=$failure" }
    }

    private fun inquiryId(payload: String): Long? =
        try { JSON.readTree(payload).path("inquiryId").takeIf { it.isIntegralNumber }?.asLong() } catch (_: JacksonException) { null }

    companion object {
        const val TYPE = "inquiry-reply-mail"
        private val JSON: JsonMapper = JsonMapper.builder().build()
        private val LINE_BREAKS = Regex("[\\r\\n]+")
    }
}

/**
 * 운영자가 답하면 문의한 사람에게 메일을 보낸다 — `skeleton.inquiry.reply-mail.enabled=true` 이고 `MailSender`(notification-mail) · `JobQueue`(job-queue-jdbc) 빈이 다 있을 때만.
 * 켰는데 하나라도 없으면 [InquiryAutoConfiguration] 이 기동을 막는다. inquiry 는 두 모듈을 `compileOnly` 로만 안다.
 * 작업은 답 저장과 같은 트랜잭션에서 넣는다(`InquiryAdminService.reply`) — 답이 되돌아가면 작업도 없고, 답이 남으면 프로세스가 죽어도 작업이 남는다.
 */
@AutoConfiguration(
    before = [InquiryAutoConfiguration::class],
    afterName = ["dev.sumin.skeleton.jobqueue.jdbc.JobQueueJdbcAutoConfiguration", "dev.sumin.skeleton.notification.mail.NotificationMailAutoConfiguration"],
)
@ConditionalOnProperty("skeleton.inquiry.reply-mail.enabled", havingValue = "true")
@ConditionalOnClass(name = ["dev.sumin.skeleton.jobqueue.jdbc.JobQueue", "dev.sumin.skeleton.notification.mail.MailSender"])
@ConditionalOnBean(type = ["dev.sumin.skeleton.jobqueue.jdbc.JobQueue", "dev.sumin.skeleton.notification.mail.MailSender"])
class InquiryReplyMailAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun inquiryReplyMails(properties: InquiryProperties): InquiryReplyMails = DefaultInquiryReplyMails(properties.replyMail.defaultLocale)

    @Bean
    @ConditionalOnMissingBean(name = ["inquiryReplyMailListener"])
    fun inquiryReplyMailListener(queue: JobQueue): InquiryReplyListener = InquiryReplyListener { inquiry ->
        if (inquiry.replyEmail != null) queue.enqueue(InquiryReplyMailJobHandler.TYPE, """{"inquiryId":${inquiry.id}}""")
    }

    @Bean
    @ConditionalOnMissingBean(name = ["inquiryReplyMailJobHandler"])
    fun inquiryReplyMailJobHandler(repository: InquiryRepository, mails: InquiryReplyMails, sender: MailSender): JobHandler =
        InquiryReplyMailJobHandler(repository, mails, sender)
}
