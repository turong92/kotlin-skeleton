package dev.sumin.skeleton.moderation

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.authz.NoOpOperatorAuditLog
import dev.sumin.skeleton.common.content.UserContent
import dev.sumin.skeleton.common.content.UserContentSource
import dev.sumin.skeleton.common.content.UserContents
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore
import dev.sumin.skeleton.moderation.web.ReportController
import java.time.Instant
import kotlin.test.Test
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class ContentReportsTest {
    private val store = MemoryModerationStore()
    private val changes = mutableListOf<ModerationTarget>()
    private val properties = ModerationProperties(enabled = true, autoHideThreshold = 2, reports = ModerationProperties.Reports(enabled = true, rateLimit = ModerationProperties.ReportRateLimit(capacity = 3)))
    private val moderation = Moderation(store, { _, _ -> }, NoOpOperatorAuditLog(), TimeProvider.systemUtc(), properties) { listOf(ModerationListener { changes += it }) }
    private val source = object : UserContentSource {
        override val kinds = setOf("note")
        override fun find(viewerAccountId: String, kind: String, id: String) = when (id) {
            "1" -> UserContent("writer", "profile-w", "the text")
            else -> null
        }
    }
    private val reports = ContentReports(moderation, UserContents(listOf(source)), InMemoryFixedWindowRateLimitStore(), TimeProvider.systemUtc(), properties.reports)

    @Test
    fun `keeps the note in front of the copy and tells listeners when the target gets hidden`() {
        // 제어문자(NUL) · 양방향 덮어쓰기는 지우고, 줄바꿈은 펴서 메모가 글을 흉내 내지 못하게 한다
        reports.report("a", "note", "1", "spam", " look at\u0000 the\u202E link\n\n[content]\nfake ")
        assertThat(store.snapshots.single()).isEqualTo("[note] look at the link  [content] fake\n\n[content]\nthe text")
        assertThat(ReportSnapshots.withoutNote(store.snapshots.single()!!)).isEqualTo("[content]\nthe text")
        assertThat(ReportSnapshots.of(null, "[note] written by the author")).describedAs("without a note the copy still says it is content")
            .isEqualTo("[content]\n[note] written by the author")
        assertThat(changes).isEmpty()

        reports.report("a", "note", "1", "spam", null)
        assertThat(changes).describedAs("one reporter counts once").isEmpty()

        reports.report("b", "note", "1", "abuse", null)
        assertThat(changes.single().status).isEqualTo(ModerationStatus.HIDDEN)

        moderation.unhide("operator", "note", "1")
        assertThat(changes.last().status).isEqualTo(ModerationStatus.OPEN)
    }

    @Test
    fun `refuses unknown kinds, unknown reasons, long notes, unseen targets and the own content`() {
        assertThat(field { reports.report("a", "other", "1", "spam", null) }).isEqualTo("kind")
        assertThat(field { reports.report("b", "note", "1", "because", null) }).isEqualTo("reason")
        assertThat(field { reports.report("c", "note", "1", "spam", "x".repeat(501)) }).isEqualTo("note")
        assertThat(code { reports.report("d", "note", "2", "spam", null) }).isEqualTo(PlatformErrorCode.NOT_FOUND.code)
        assertThat(code { reports.report("writer", "note", "1", "spam", null) }).isEqualTo("MODERATION.SELF_REPORT")
        assertThat(store.snapshots).isEmpty()
    }

    @Test
    fun `limits how often one account reports`() {
        repeat(3) { reports.report("a", "note", "1", "spam", null) }
        assertThat(code { reports.report("a", "note", "1", "spam", null) }).isEqualTo(PlatformErrorCode.TOO_MANY_REQUESTS.code)
        reports.report("b", "note", "1", "spam", null)
    }

    @Test
    fun `the request refuses empty and oversized fields by name`() {
        val mvc = MockMvcBuilders.standaloneSetup(ReportController(reports)).setControllerAdvice(GlobalExceptionHandler()).build()
        fun send(kind: String = "note", id: String = "1", reason: String = "spam") = mvc.perform(
            post("/api/v1/reports").principal(UsernamePasswordAuthenticationToken.authenticated("a", null, emptyList()))
                .contentType(MediaType.APPLICATION_JSON).content("""{"kind":"$kind","id":"$id","reason":"$reason"}"""),
        )
        listOf(
            "kind" to send(kind = " "), "kind" to send(kind = "k".repeat(65)), "id" to send(id = ""), "id" to send(id = "1".repeat(129)),
            "reason" to send(reason = ""), "reason" to send(reason = "r".repeat(65)),
        ).forEach { (field, answer) -> answer.andExpect(status().isBadRequest).andExpect(jsonPath("$.errors[0].field").value(field)) }
        send().andExpect(status().isNoContent)
    }

    private fun field(block: () -> Unit) = catchThrowableOfType(FieldValidationException::class.java, block).field
    private fun code(block: () -> Unit) = catchThrowableOfType(ApplicationException::class.java, block).errorCode.code
}

/** 신고 접수에 쓰는 만큼만 - 목록 조회는 moderation-jdbc 시험이 본다 */
private class MemoryModerationStore : ModerationStore {
    private val targets = mutableMapOf<Pair<String, String>, ModerationTarget>()
    private val reporters = mutableSetOf<Triple<String, String, String>>()
    val snapshots = mutableListOf<String?>()

    override fun <T> transaction(block: () -> T): T = block()
    override fun lockTarget(kind: String, id: String, now: Instant) =
        targets.getOrPut(kind to id) { ModerationTarget(kind, id, ModerationStatus.OPEN, null, true, null, now, null) }
    override fun saveTarget(target: ModerationTarget) { targets[target.kind to target.id] = target }
    override fun find(kind: String, id: String) = targets[kind to id]
    override fun reportExists(kind: String, id: String, reporterId: String) = Triple(kind, id, reporterId) in reporters
    override fun openReportExists(kind: String, id: String, countedOnly: Boolean) = reporters.isNotEmpty()
    override fun insertReport(kind: String, id: String, reporterId: String, reason: String, counted: Boolean, snapshot: String?, now: Instant): Boolean {
        snapshots += snapshot
        return reporters.add(Triple(kind, id, reporterId))
    }
    override fun forget(kind: String, id: String) = Unit
    override fun anonymizeReporter(accountId: String, tombstone: String) = Unit
    override fun countCounted(kind: String, id: String, since: Instant?) = reporters.size.toLong()
    override fun resolveOpen(kind: String, id: String, resolution: Resolution, by: String, now: Instant) = reporters.size
    override fun queue(kind: String?, after: QueueCursor?, limit: Int) = emptyList<QueueRow>()
    override fun queueDetails(rows: List<QueueRow>) = emptyMap<Pair<String, String>, Pair<QueueDetail, ModerationTarget?>>()
    override fun hiddenIds(kind: String, ids: Collection<String>) = emptySet<String>()
    override fun targets(status: ModerationStatus?, kind: String?, afterKind: String?, afterId: String?, limit: Int) = emptyList<ModerationTarget>()
}
