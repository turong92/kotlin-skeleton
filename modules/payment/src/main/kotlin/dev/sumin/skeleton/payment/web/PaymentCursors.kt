package dev.sumin.skeleton.payment.web

import dev.sumin.skeleton.common.TimeIdCursor
import dev.sumin.skeleton.payment.OrderCursor
import dev.sumin.skeleton.payment.RefundCursor
import dev.sumin.skeleton.payment.WebhookEventCursor

/** 목록 커서의 글자 모양 — [TimeIdCursor] 에 목록마다 다른 종류를 붙인다. 종류가 달라 한 목록의 커서를 다른 목록에 쓰면 거절된다. */
internal object PaymentCursors {
    fun order(c: OrderCursor): String = TimeIdCursor.encode(c.createdAt, c.id, kind = "o")
    fun refund(c: RefundCursor): String = TimeIdCursor.encode(c.requestedAt, c.id, kind = "r")
    fun webhook(c: WebhookEventCursor): String = TimeIdCursor.encode(c.receivedAt, c.id.toString(), kind = "w")

    fun order(text: String?): OrderCursor? = TimeIdCursor.decode(text, kind = "o")?.let { (at, id) -> OrderCursor(at, id) }
    fun refund(text: String?): RefundCursor? = TimeIdCursor.decode(text, kind = "r")?.let { (at, id) -> RefundCursor(at, id) }
    fun webhook(text: String?): WebhookEventCursor? =
        TimeIdCursor.decode(text, kind = "w")?.let { (at, id) -> WebhookEventCursor(at, id.toLongOrNull() ?: throw TimeIdCursor.invalid()) }
}
