package dev.sumin.skeleton.moderation

/**
 * 사용자 신고([ContentReports])의 사본 모양: 신고자의 메모가 있으면 첫 줄 `[note] …`(한 줄)와 빈 줄, 그다음 `[content]` 줄부터 글이다.
 * 글 앞에 언제나 `[content]` 가 있어 글쓴이가 제목을 `[note] …` 로 써도 신고자의 말로 보이지 않고, 메모가 한 줄이라 신고자도 글을 흉내 내지 못한다.
 */
object ReportSnapshots {
    private val NOTE = Regex("^\\[note] [^\\n]*(\\n\\n(?=\\[content]\\n)|\\z)")

    /** [note] 는 한 줄로 정리한 것 */
    fun of(note: String?, content: String?): String? =
        listOfNotNull(note?.let { "[note] $it" }, content?.ifEmpty { null }?.let { "[content]\n$it" }).joinToString("\n\n").ifEmpty { null }

    /** 신고자의 메모를 뺀 사본 — 신고자가 탈퇴하면 저장소가 이것으로 바꾼다. 앱이 직접 넣은 다른 모양의 사본은 그대로 */
    fun withoutNote(snapshot: String): String? = snapshot.replace(NOTE, "").ifEmpty { null }
}
