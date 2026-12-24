package dev.sumin.skeleton.app.sample.board

import com.jayway.jsonpath.JsonPath
import dev.sumin.skeleton.app.sample.TestcontainersConfiguration
import dev.sumin.skeleton.app.sample.notes.SampleIntegrationTest
import dev.sumin.skeleton.authorprofile.AuthorAdoption
import dev.sumin.skeleton.authorprofile.AuthorProfileService
import dev.sumin.skeleton.common.author.AuthorAdoptionListener
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request

/**
 * 게시판의 신고 · 차단 한 바퀴 — 진짜 PostgreSQL · 보안 체인 · 모듈(moderation + user-block 과 그 저장소)이 앱 설정과 함께 돈다.
 * 평범한 사용자 셋이 필요해 누출 시험의 시드를 쓴다. 주고받은 모든 응답에서 평범한 사용자의 계정 id 를 찾는다([call]).
 */
@SpringBootTest(properties = ["skeleton.job-queue.poll-interval=200ms", "spring.config.import=classpath:leak-seeds.yml", "skeleton.moderation.reports.rate-limit.capacity=1000"])
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, SampleIntegrationTest.FakeStorageConfiguration::class)
class BoardSafetyIntegrationTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var profiles: AuthorProfileService
    @Autowired lateinit var adoptions: List<AuthorAdoptionListener>
    @Autowired @Qualifier("authorProfileAdoptionRunner") lateinit var adoptionRunner: ApplicationRunner

    private lateinit var author: String
    private lateinit var reader: String
    private lateinit var third: String
    private lateinit var moderator: String
    private lateinit var admin: String

    private class Reply(val status: Int, val body: String) {
        fun <T> read(path: String): T = JsonPath.read(body, path)
        fun ok(): Reply = also { assertTrue(status in 200..299, "$status $body") }
        fun fails(expected: Int, code: String? = null): Reply = also {
            assertEquals(expected, status, body)
            if (code != null) assertTrue("\"$code\"" in body, "expected $code in $body")
        }
    }

    @BeforeEach
    fun reset() {
        listOf("board_comments", "board_posts", "moderation_reports", "moderation_targets", "user_blocks", "jobs").forEach { jdbc.sql("delete from $it").update() }
        author = login("xavier"); reader = login("yolanda"); third = login("vera"); moderator = login("mod"); admin = login("admin")
    }

    private fun login(who: String): String =
        call("POST", "/api/v1/auth/login", null, """{"email":"$who.leak@example.com","password":"password"}""", scan = false).ok().read("$.value.accessToken")

    private fun call(method: String, path: String, token: String?, json: String? = null, scan: Boolean = true): Reply {
        val builder = request(HttpMethod.valueOf(method), path).header("Idempotency-Key", UUID.randomUUID().toString())
        token?.let { builder.header("Authorization", "Bearer $it") }
        json?.let { builder.contentType(MediaType.APPLICATION_JSON).content(it) }
        val response = mvc.perform(builder).andReturn().response
        val reply = Reply(response.status, response.getContentAsString(Charsets.UTF_8))
        if (scan) listOf("acc_leak_x", "acc_leak_y", "acc_leak_v").forEach { assertFalse(it in reply.body, "$method $path shows the account id $it: ${reply.body}") }
        return reply
    }

    private fun write(token: String, path: String, fields: String): Long {
        val profile = call("GET", "/api/v1/author-profiles", token).ok().read<String>("$.values[0].id")
        return call("POST", path, token, """{$fields,"authorId":"$profile"}""").ok().read<Number>("$.value.id").toLong()
    }

    private fun newPost(token: String): Long = write(token, POSTS, """"title":"제목","body":"본문"""")
    private fun newComment(token: String, post: Long): Long = write(token, "$POSTS/$post/comments", """"body":"댓글 본문"""")

    private fun view(token: String?, post: Long) = call("GET", "$POSTS/$post", token)
    private fun status(post: Long): String = view(moderator, post).ok().read("$.value.status")
    private fun listed(token: String): Pair<List<Int>, Int> = call("GET", POSTS, token).ok().let { it.read<List<Int>>("$.values[*].id") to it.read("$.pagination.totalElements") }
    private fun comments(token: String, post: Long) = call("GET", "$POSTS/$post/comments", token).ok()

    /** 신고를 보낸다 — 신고자는 [token] 의 계정 */
    private fun report(token: String?, kind: String, id: Long) = call("POST", "/api/v1/reports", token, """{"kind":"$kind","id":"$id","reason":"spam"}""")
    private fun reportByAll(kind: String, id: Long) = listOf(reader, third, moderator).forEach { report(it, kind, id).fails(204) }
    private fun operate(token: String?, kind: String, id: Long, action: String) = call("POST", "/api/v1/admin/moderation/targets/$kind/$id/$action", token)
    private fun boardModeration(post: Long, status: String) = call("PUT", "$POSTS/$post/moderation", moderator, """{"status":"$status"}""")

    @Test
    fun `reports hide a post at the threshold and dismissing them brings it back`() {
        val post = newPost(author)
        val other = newPost(reader)
        report(reader, POST, post).fails(204)
        report(reader, POST, post).fails(204)   // 두 번째는 세지 않는다 - 답은 같다
        report(third, POST, post).fails(204)
        view(reader, post).ok()

        report(moderator, POST, post).fails(204)

        view(reader, post).fails(404, "BOARD.POST_NOT_FOUND")
        assertEquals(listOf(other.toInt()) to 1, listed(reader))
        assertEquals("HIDDEN", view(author, post).ok().read("$.value.status"))
        val queue = call("GET", "/api/v1/admin/moderation/queue", admin).ok()
        assertEquals(listOf(post.toString()), queue.read("$.values[*].targetId"))
        assertEquals(3, queue.read("$.values[0].openReports"))

        operate(moderator, POST, post, "dismiss").fails(403)   // 게시판 운영 권한만으로는 신고를 처리하지 못한다
        operate(admin, POST, post, "dismiss").ok()
        assertEquals("PUBLISHED", view(reader, post).ok().read("$.value.status"))
        assertEquals(2, listed(reader).second)

        // 글 상태는 신고와 같은 트랜잭션에서 이미 맞았다 - 큐에 남는 일도 앱이 받아 끝낸다 (받는 이가 없으면 유예 뒤 DEAD 경보가 된다)
        val deadline = System.nanoTime() + 10_000_000_000
        while (unfinishedJobs().isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(100)
        assertEquals(emptyList(), unfinishedJobs())
    }

    private fun unfinishedJobs(): List<String> =
        jdbc.sql("select job_type || ':' || status || ':' || coalesce(last_error, '') from jobs where job_type = 'moderation.changed' and status <> 'DONE'").query(String::class.java).list().filterNotNull()

    @Test
    fun `dismissing reports does not bring back what an operator hid on the board or the author deleted`() {
        val operatorHid = newPost(author)
        val authorDeleted = newPost(author)
        listOf(operatorHid, authorDeleted).forEach { reportByAll(POST, it) }
        boardModeration(operatorHid, "HIDDEN").ok()
        call("DELETE", "$POSTS/$authorDeleted", author).ok()

        listOf(operatorHid, authorDeleted).forEach { operate(admin, POST, it, "dismiss").ok() }

        assertEquals("HIDDEN", status(operatorHid))
        assertEquals("DELETED", status(authorDeleted))
        assertEquals(emptyList<Int>() to 0, listed(reader))
    }

    /** 게시판에서만 풀면 신고 쪽은 «숨김» 으로 남아 새 신고가 다시 와도 자동으로 안 가려진다 — 그래서 신고 관리에서 먼저 풀게 한다 */
    @Test
    fun `what reports hid cannot be reopened on the board until the reports are settled`() {
        val post = newPost(author)
        val comment = newComment(author, post)
        val commentPath = "$POSTS/$post/comments/$comment/moderation"
        reportByAll(COMMENT, comment)
        call("PUT", commentPath, moderator, """{"status":"PUBLISHED"}""").fails(409, "BOARD.HIDDEN_BY_REPORTS")
        reportByAll(POST, post)
        boardModeration(post, "PUBLISHED").fails(409, "BOARD.HIDDEN_BY_REPORTS")
        boardModeration(post, "HIDDEN").ok()   // 운영자가 자기 손으로도 가려 둔다 - 그래도 신고 쪽이 먼저다
        boardModeration(post, "PUBLISHED").fails(409, "BOARD.HIDDEN_BY_REPORTS")
        assertEquals("HIDDEN", status(post))

        operate(admin, POST, post, "dismiss").ok()
        assertEquals("HIDDEN", status(post), "the operator's own hide stays")
        boardModeration(post, "PUBLISHED").ok()
        view(reader, post).ok()
    }

    @Test
    fun `a draft the reports hold stays a draft and cannot be published until they are settled`() {
        val post = newPost(author)
        fun save(status: String) = call("PATCH", "$POSTS/$post", author, """{"status":"$status"}""")
        report(reader, POST, post).fails(204)
        save("DRAFT").ok()
        operate(admin, POST, post, "hide").ok()

        assertEquals("DRAFT", status(post))
        save("PUBLISHED").fails(409, "BOARD.HIDDEN_BY_REPORTS")
        operate(admin, POST, post, "unhide").ok()
        assertEquals("DRAFT", status(post), "settling reports never publishes a draft")
        save("PUBLISHED").ok()
        view(reader, post).ok()
    }

    @Test
    fun `a blocked author disappears for the blocker only and comes back after unblocking`() {
        val theirs = newPost(author)
        val mine = newPost(reader)
        val theirComment = newComment(author, mine)
        newComment(author, theirs)
        val body = """{"kind":"$POST","id":"$theirs"}"""
        val blockedSees = { listOf(view(author, mine), comments(author, mine), view(author, theirs), call("GET", POSTS, author)).map { it.status to it.body.replace(VOLATILE, "") } }
        val before = blockedSees()

        val block = call("POST", "/api/v1/blocks", reader, body).ok()
        assertFalse("prf_" in block.body, "the block row does not tell which profile was blocked: ${block.body}")
        call("GET", "/api/v1/blocks", reader).ok().let { assertEquals(1, it.read("$.pagination.totalElements")); assertFalse("prf_" in it.body, it.body) }

        assertEquals(listOf(mine.toInt()) to 1, listed(reader))
        view(reader, theirs).fails(404, "BOARD.POST_NOT_FOUND")
        comments(reader, mine).let { assertFalse("댓글 본문" in it.body, it.body); assertFalse("Xavier" in it.body, it.body) }
        assertEquals(2, listed(third).second)
        assertTrue("댓글 본문" in comments(third, mine).body)
        assertEquals(before, blockedSees(), "the blocked person sees exactly what they saw before")

        val id = block.read<String>("$.value.id")
        call("DELETE", "/api/v1/blocks/$id", third).fails(204)   // 남의 차단은 못 푼다 - 답으로 구별되지 않는다
        assertEquals(1, listed(reader).second)
        call("DELETE", "/api/v1/blocks/$id", reader).fails(204)
        assertEquals(2, listed(reader).second)
        view(reader, theirs).ok()
        assertEquals(listOf(theirComment.toInt()), comments(reader, mine).read("$.values[*].id"))
        assertTrue("댓글 본문" in comments(reader, mine).body)
    }

    /** 작성자 프로필을 켜기 전의 모양 — 글에는 공개 작성자 id 가 없고, 차단은 계정 id 를 가리키고, 넘겨받은 적이 없다 */
    private fun oldPostBlockedBy(token: String): Long {
        val post = newPost(author)
        call("POST", "/api/v1/blocks", token, """{"kind":"$POST","id":"$post"}""").ok()
        jdbc.sql("update board_posts set author_ref = null").update()
        jdbc.sql("update user_blocks set blocked_author_id = blocked_account_id").update()
        jdbc.sql("update author_profiles set adopted_at = null").update()
        return post
    }

    private fun assertHiddenFrom(token: String, post: Long) {
        assertEquals(emptyList<Int>() to 0, listed(token))
        view(token, post).fails(404, "BOARD.POST_NOT_FOUND")
    }

    @Test
    fun `an old block still hides the old post after the startup run moved both to the first profile`() {
        val post = oldPostBlockedBy(reader)

        adoptionRunner.run(DefaultApplicationArguments())

        assertEquals(1, jdbc.sql("select count(*) from board_posts p join user_blocks b on b.blocked_author_id = p.author_ref where p.id = :id").param("id", post).query(Int::class.java).single())
        assertHiddenFrom(reader, post)
        view(third, post).ok()
    }

    /** 글만 옮겨지면 차단이 풀려 보인다 — 그 계정이 끝난 것으로 표시되지 않아 다음 목록 조회가 마저 옮긴다 */
    @Test
    fun `when only the block fails to move, the author's next profile list moves it`() {
        val post = oldPostBlockedBy(reader)
        val blockFails = adoptions.map {
            if (it.name != "user-block") it
            else object : AuthorAdoptionListener by it { override fun adopt(accountId: String, authorId: String): Int = error("down") }
        }

        AuthorAdoption({ blockFails }, profiles).run()
        view(reader, post).ok()

        call("GET", "/api/v1/author-profiles", author).ok()
        assertHiddenFrom(reader, post)
    }

    /** 문턱을 넘긴 신고 바로 뒤의 차단 — 대상은 방금 가려졌다. 신고하지 않은 사람 · 운영자의 결정 · 지운 것은 없는 것과 같은 답이다 */
    @Test
    fun `those who reported can still block the author of what got hidden, nobody else can tell it exists`() {
        fun block(kind: String, id: Long, token: String = moderator) = call("POST", "/api/v1/blocks", token, """{"kind":"$kind","id":"$id"}""")
        val post = newPost(author)
        val open = newPost(reader)
        val comment = newComment(author, open)
        listOf(POST to post, COMMENT to comment).forEach { (kind, id) ->
            reportByAll(kind, id)
            block(kind, id, admin).fails(404, "COMMON.NOT_FOUND")
            call("DELETE", "/api/v1/blocks/" + block(kind, id).ok().read<String>("$.value.id"), moderator).fails(204)
            report(moderator, kind, id).fails(404)   // 가려진 것은 새로 신고할 수 없다 - 전과 같다
        }

        operate(admin, POST, post, "uphold").ok()
        val hiddenOnBoard = newPost(author).also { boardModeration(it, "HIDDEN").ok() }
        val deleted = newPost(author).also { reportByAll(POST, it); call("DELETE", "$POSTS/$it", author).ok() }
        listOf(post, hiddenOnBoard, deleted, 999_999_999L).forEach { block(POST, it).fails(404, "COMMON.NOT_FOUND") }
    }

    @Test
    fun `your own writing cannot be reported or blocked, and both need a sign-in`() {
        val post = newPost(author)
        val target = """{"kind":"$POST","id":"$post"}"""
        report(author, POST, post).fails(400, "MODERATION.SELF_REPORT")
        call("POST", "/api/v1/blocks", author, target).fails(400, "USER_BLOCK.SELF_BLOCK")

        report(null, POST, post).fails(401)
        call("POST", "/api/v1/blocks", null, target).fails(401)
        call("GET", "/api/v1/blocks", null).fails(401)
        call("DELETE", "/api/v1/blocks/x", null).fails(401)
        operate(null, POST, post, "dismiss").fails(401)
    }

    /** 문턱을 넘기는 신고와 글쓴이의 삭제가 겹친다 — 어느 쪽이 먼저든 지운 것이 이기고, 댓글 수가 어긋나지 않는다 */
    @Test
    fun `a delete racing the report that crosses the threshold always wins`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(8) {
                val post = newPost(author)
                val parent = newPost(reader)
                val comment = newComment(author, parent)
                listOf(POST to post, COMMENT to comment).forEach { (kind, id) ->
                    report(reader, kind, id).fails(204)
                    report(third, kind, id).fails(204)
                    val path = if (kind == POST) "$POSTS/$id" else "$POSTS/$parent/comments/$id"
                    val go = CountDownLatch(1)
                    val reported = pool.submit<Reply> { go.await(); report(moderator, kind, id) }
                    val deleted = pool.submit<Reply> { go.await(); call("DELETE", path, author) }
                    go.countDown()
                    deleted.get().ok()
                    assertTrue(reported.get().status in setOf(204, 404), "${reported.get().status} ${reported.get().body}")
                    operate(admin, kind, id, "dismiss").ok()
                }
                assertEquals("DELETED", status(post))
                assertEquals("DELETED", jdbc.sql("select status from board_comments where id = :id").param("id", comment).query(String::class.java).single())
                assertEquals(0, view(reader, parent).ok().read("$.value.commentCount"))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object {
        const val POSTS = "/api/v1/boards/general/posts"
        const val POST = "board.post"
        const val COMMENT = "board.comment"
        /** 볼 때마다 바뀌는 칸 - 조회 수와 응답 메타(추적 id · 시각) */
        val VOLATILE = Regex(""""viewCount":\d+|"meta":\{[^}]*\}""")
    }
}
