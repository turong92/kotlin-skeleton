package dev.sumin.skeleton.userblock.jdbc

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.author.AuthorAdoptionListener
import dev.sumin.skeleton.common.author.AuthorCard
import dev.sumin.skeleton.common.author.AuthorDirectory
import dev.sumin.skeleton.common.content.UserContent
import dev.sumin.skeleton.common.content.UserContentSource
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import dev.sumin.skeleton.userblock.BlockedAuthors
import dev.sumin.skeleton.userblock.UserBlocks
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/** 글 id 는 `계정/작성자` 모양 - 계정 하나가 작성자 이름을 여럿 쓸 수 있다 */
@SpringBootConfiguration
@EnableAutoConfiguration
class UserBlockJdbcTestApplication {
    @Bean
    fun notes(): UserContentSource = object : UserContentSource {
        override val kinds = setOf("note")
        override fun find(viewerAccountId: String, kind: String, id: String) =
            if (id == "guest") UserContent(null, null) else UserContent(id.substringBefore('/'), id.substringAfter('/'))
    }

    @Bean
    fun names(): AuthorDirectory = AuthorDirectory { ids, _ -> ids.associateWith { AuthorCard("name of $it") } }
}

/** 두 방언에서 같은 뜻인지 - 멱등 · 동시에 두 번 · 남의 차단에 손대기 · 상한 · 쪽 나눔 · 탈퇴 */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [UserBlockJdbcTestApplication::class])
class UserBlockDbTest {
    @Autowired lateinit var blocks: UserBlocks
    @Autowired lateinit var blocked: BlockedAuthors
    @Autowired lateinit var erasures: List<AccountErasureListener>
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var adoptions: ObjectProvider<AuthorAdoptionListener>

    private val adoption get() = adoptions.single { it.name == "user-block" }

    private fun account() = "acc-" + UUID.randomUUID().toString().take(12)

    @Test
    fun `an old block on an account id moves to its new author id and other names stay`() {
        val me = account()
        val other = account()
        blocks.block(me, "note", "$other/$other")
        blocks.block(me, "note", "$other/second-$other")
        blocks.block(account(), "note", "$other/$other")

        assertEquals(2, adoption.adopt(other, "prf_$other"))
        assertEquals(setOf("prf_$other", "second-$other"), blocked.all(me))
        assertEquals(0, adoption.adopt(other, "prf_$other"))
    }

    @Test
    fun `someone who already blocked the new author id keeps that one row`() {
        val me = account()
        val other = account()
        blocks.block(me, "note", "$other/$other")
        val kept = blocks.block(me, "note", "$other/prf_$other").block.id
        val another = account()
        blocks.block(another, "note", "$other/$other")

        assertEquals(1, adoption.adopt(other, "prf_$other"))
        assertEquals(listOf(kept), blocks.list(me, 0, 10).map { it.block.id })
        assertEquals(setOf("prf_$other"), blocked.all(another))
    }

    /** 지우기와 옮기기 사이에 그 사람이 새 id 도 차단했다 — 옮기기가 유니크에 걸린다 */
    @Test
    fun `a new block arriving in the middle of the move does not fail the account`() {
        val me = account()
        val other = account()
        blocks.block(me, "note", "$other/$other")
        val named = NamedParameterJdbcTemplate(jdbc)
        var updates = 0
        val racing = object : NamedParameterJdbcTemplate(jdbc) {
            override fun update(sql: String, paramMap: Map<String, *>): Int {
                if (sql.startsWith("update") && updates++ == 0) blocks.block(me, "note", "$other/prf_$other")
                return named.update(sql, paramMap)
            }
        }

        JdbcUserBlockAuthorAdoption(racing).adopt(other, "prf_$other")

        assertEquals(2, updates)
        assertEquals(setOf("prf_$other"), blocked.all(me))
        assertEquals(1, blocks.count(me))
    }

    @Test
    fun `an author id equal to the account id leaves the blocks alone`() {
        val me = account()
        val other = account()
        blocks.block(me, "note", "$other/$other")
        assertEquals(0, adoption.adopt(other, other))
        assertEquals(setOf(other), blocked.all(me))
    }

    @Test
    fun `pending accounts come once each in order after the cursor and leave when adopted`() {
        val tag = "acc-cur-" + UUID.randomUUID().toString().take(8)
        listOf("c", "a", "b").forEach { blocks.block(account(), "note", "$tag-$it/$tag-$it") }
        blocks.block(account(), "note", "$tag-a/$tag-a")
        blocks.block(account(), "note", "$tag-d/prf_$tag")   // 이미 새 id 로 건 차단
        val mine = { after: String? -> adoption.pendingAccounts(100_000, after).filter { it.startsWith(tag) } }

        assertEquals(listOf("$tag-a", "$tag-b", "$tag-c"), mine(null))
        assertEquals(listOf("$tag-b", "$tag-c"), mine("$tag-a"))
        assertEquals(listOf("$tag-b"), adoption.pendingAccounts(1, "$tag-a"))
        adoption.adopt("$tag-b", "prf_b_$tag")
        assertEquals(listOf("$tag-a", "$tag-c"), mine(null))
    }

    @Test
    fun `blocking twice keeps one row and blocks only the pointed name`() {
        val me = account()
        val other = account()
        val first = blocks.block(me, "note", "$other/name-$other")
        val second = blocks.block(me, "note", "$other/name-$other")
        assertEquals(first.block.id, second.block.id)
        assertEquals("name of name-$other", first.author?.name)
        assertEquals(setOf("name-$other"), blocked.all(me))
        assertEquals(emptySet(), blocked.all(other), "the blocked account sees nothing")
    }

    @Test
    fun `the same block arriving at once makes one row`() {
        val me = account()
        val barrier = CyclicBarrier(8)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val ids = pool.invokeAll(List(8) { Callable { barrier.await(); blocks.block(me, "note", "x/same").block.id } }).map { it.get() }
            assertEquals(1, ids.toSet().size)
            assertEquals(1, blocks.count(me))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `refuses own content, content without an author, unknown kinds and more than the limit`() {
        val me = account()
        assertEquals("USER_BLOCK.SELF_BLOCK", assertFailsWith<ApplicationException> { blocks.block(me, "note", "$me/other-name") }.errorCode.code)
        assertEquals("USER_BLOCK.NO_AUTHOR", assertFailsWith<ApplicationException> { blocks.block(me, "note", "guest") }.errorCode.code)
        assertEquals("kind", assertFailsWith<FieldValidationException> { blocks.block(me, "nope", "a/a") }.field)
        listOf("a", "b", "c").forEach { blocks.block(me, "note", "$it/$it") }
        assertEquals("USER_BLOCK.LIMIT_REACHED", assertFailsWith<ApplicationException> { blocks.block(me, "note", "d/d") }.errorCode.code)
        blocks.block(me, "note", "a/a")   // 이미 있는 것은 상한에 닿아도 된다
    }

    @Test
    fun `lists newest first in pages and only the owner can unblock`() {
        val me = account()
        val stranger = account()
        val ids = listOf("a", "b", "c").map { blocks.block(me, "note", "$it/$it").block.id }
        assertEquals(ids.reversed(), (blocks.list(me, 0, 2) + blocks.list(me, 2, 2)).map { it.block.id })
        assertEquals(emptyList(), blocks.list(stranger, 0, 10))

        blocks.unblock(stranger, ids[0])
        assertEquals(3, blocks.count(me))
        blocks.unblock(me, ids[0])
        blocks.unblock(me, ids[0])
        assertEquals(setOf("b", "c"), blocked.all(me))
    }

    @Test
    fun `erasing an account removes the blocks it made and the blocks on it`() {
        val leaving = account()
        val staying = account()
        blocks.block(leaving, "note", "$staying/name-$staying")
        blocks.block(staying, "note", "$leaving/name-$leaving")
        blocks.block(staying, "note", "third/third")

        repeat(2) { erasures.single { it.name == "user-block" }.erase(ErasureRequest(leaving, "deleted:x")) }

        assertEquals(setOf("third"), blocked.all(staying))
        assertEquals(0, jdbc.queryForObject("select count(*) from user_blocks where blocker_id = ? or blocked_account_id = ?", Int::class.java, leaving, leaving))
    }
}
