package dev.sumin.skeleton.inquiry

import java.time.Instant

enum class InquiryKind { QUESTION, FEATURE, BUG, OTHER }

enum class InquiryStatus { NEW, DONE }

/**
 * 문의 한 건. 본문 · [replyEmail] 은 개인정보다 — 로그 · 경보에 싣지 않는다.
 * [accountId] 는 로그인해서 보냈을 때만(계정이 지워지면 `inquiry` 가 끊는다), [context] 는 앱이 붙이는 선택 문자열(예: 어느 페이지에서 왔는지).
 */
data class Inquiry(
    val id: Long,
    val kind: InquiryKind,
    val body: String,
    val replyEmail: String?,
    val accountId: String?,
    val context: String?,
    val lang: String,
    val status: InquiryStatus,
    val createdAt: Instant,
    val handledAt: Instant?,
    /** 운영자의 답 — 없으면 아직 답하지 않은 것 */
    val reply: InquiryReply? = null,
)

/** 운영자의 답 — 문의마다 한 번. [body] 는 개인정보가 섞일 수 있어 로그 · 경보에 싣지 않는다. [by] 는 쓴 운영자(앱이 정한 문자열) */
data class InquiryReply(val body: String, val at: Instant, val by: String) {
    override fun toString() = "InquiryReply(body=<redacted>, at=$at, by=$by)"
}

/** 목록 거름 조건 — null 은 거르지 않는다. [replied] 는 답이 있는 것(true) · 없는 것(false) */
data class InquiryFilter(val status: InquiryStatus? = null, val kind: InquiryKind? = null, val replied: Boolean? = null)

/** 한 쪽(0부터)과 거름 조건에 맞는 전체 수 */
data class InquiryPage(val items: List<Inquiry>, val total: Long, val page: Int, val size: Int)

/**
 * 관리 화면용 **읽기 전용** 포트 — 다른 프로세스(통합 어드민)가 앱 DB 를 직접 읽을 때 쓴다. 쓰기(답 · 처리 표시)는 앱 api 를 거친다.
 * 최신순(`created_at desc, id desc`). 본문 · 이메일 원문이 들므로 읽기 기록은 부르는 쪽이 남긴다.
 */
interface InquiryAdminReader {
    fun page(filter: InquiryFilter, page: Int, size: Int): InquiryPage

    fun get(id: Long): Inquiry?
}
