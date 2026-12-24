package dev.sumin.skeleton.inquiry.mail

import dev.sumin.skeleton.inquiry.Inquiry
import java.util.Locale
import org.springframework.web.util.HtmlUtils

/** [html] 을 만들 때 값(사용자가 쓴 글 · 답)은 이스케이프한다. **[subject] 에 사용자가 쓴 글을 넣지 않는다** — 제목은 발송 실패 로그에 남는다 */
data class InquiryReplyMail(val subject: String, val text: String, val html: String?)

/** 앱이 답장 메일의 문구 · 틀을 바꾸려면 이 빈을 두면 된다 (기본: ko · en 내장). 답([Inquiry.reply])이 있는 문의만 온다 */
fun interface InquiryReplyMails {
    fun render(inquiry: Inquiry): InquiryReplyMail
}

/**
 * 내장 틀 ko · en — 문의의 언어를 따르고, ko · en 이 아니면 [defaultLocale].
 * 문의 원문은 로그인해서 보낸 문의에만 싣는다 — 로그인 없이 남의 주소를 적으면 아무 글이나 이 서비스 이름으로 그 사람에게 보낼 수 있다.
 */
class DefaultInquiryReplyMails(private val defaultLocale: String = "en") : InquiryReplyMails {
    private class Copy(val subject: String, val answer: String, val question: String, val footer: String)

    override fun render(inquiry: Inquiry): InquiryReplyMail {
        val lang = pick(inquiry.lang)
        val copy = if (lang == "ko") KO else EN
        val answer = checkNotNull(inquiry.reply) { "inquiry has no reply" }.body
        val question = inquiry.body.takeIf { inquiry.accountId != null }
        return InquiryReplyMail(
            subject = copy.subject,
            text = "${copy.answer}\n\n$answer\n\n----\n" + question?.let { "${copy.question}\n\n$it\n\n----\n" }.orEmpty() + copy.footer,
            html = "<!doctype html><html lang=\"$lang\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>" +
                "<body style=\"margin:0;padding:24px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','Apple SD Gothic Neo','Malgun Gothic',Roboto,sans-serif;line-height:1.6\">" +
                "<div style=\"max-width:560px;margin:0 auto\">" +
                "<p>${copy.answer}</p>${block(answer)}<hr style=\"border:0;border-top:1px solid #cbd2d9;margin:24px 0\">" +
                question?.let { "<p>${copy.question}</p>${block(it)}" }.orEmpty() + "<p style=\"font-size:13px\">${copy.footer}</p></div></body></html>",
        )
    }

    /** 줄바꿈은 `<br>` 로 — `white-space` 를 지우는 메일 앱에서도 문단이 남는다 */
    private fun block(value: String): String =
        "<p style=\"overflow-wrap:anywhere\">" + HtmlUtils.htmlEscape(value, "UTF-8").replace(LINE_BREAK, "<br>") + "</p>"

    private fun pick(lang: String): String {
        val tag = lang.lowercase(Locale.ROOT)
        return if (tag == "ko" || tag == "en") tag else if (defaultLocale.lowercase(Locale.ROOT).startsWith("ko")) "ko" else "en"
    }

    private companion object {
        val LINE_BREAK = Regex("\r\n|\r|\n")
        val KO = Copy("문의하신 내용에 답변드려요", "보내 주신 문의에 답변드려요.", "보내 주신 문의", "문의를 보낸 적이 없다면 이 메일을 무시하세요.")
        val EN = Copy("We replied to your inquiry", "Here is our reply to your inquiry.", "Your inquiry", "If you did not send this inquiry, ignore this email.")
    }
}
