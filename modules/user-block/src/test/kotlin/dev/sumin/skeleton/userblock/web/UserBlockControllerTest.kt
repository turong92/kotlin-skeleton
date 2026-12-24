package dev.sumin.skeleton.userblock.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.author.AuthorCard
import dev.sumin.skeleton.common.author.AuthorDirectory
import dev.sumin.skeleton.common.content.UserContent
import dev.sumin.skeleton.common.content.UserContentSource
import dev.sumin.skeleton.common.content.UserContents
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore
import dev.sumin.skeleton.userblock.UserBlock
import dev.sumin.skeleton.userblock.UserBlockProperties
import dev.sumin.skeleton.userblock.UserBlockStore
import dev.sumin.skeleton.userblock.UserBlocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.springframework.http.MediaType
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import tools.jackson.databind.json.JsonMapper

/** 응답에 상대의 계정 id 도 공개 작성자 id 도 나가지 않는다 · 로그인해야 한다 */
class UserBlockControllerTest {
    private val source = object : UserContentSource {
        override val kinds = setOf("note")
        override fun find(viewerAccountId: String, kind: String, id: String) = if (id == "missing") null else UserContent("acc_secret", "author_secret")
    }
    private val store = object : UserBlockStore {
        override fun insert(block: UserBlock) = block
        override fun find(blockerId: String, blockedAuthorId: String): UserBlock? = null
        override fun page(blockerId: String, offset: Int, size: Int) = emptyList<UserBlock>()
        override fun count(blockerId: String) = 0L
        override fun delete(blockerId: String, id: String) = Unit
        override fun blockedAuthorIds(blockerId: String) = emptySet<String>()
        override fun eraseAccount(accountId: String) = 0
    }
    private val controller = controller(UserBlockProperties())
    private val me = signedIn("me")

    private fun signedIn(id: String) = UsernamePasswordAuthenticationToken.authenticated(id, null, emptyList())

    private fun controller(properties: UserBlockProperties) = UserBlockController(
        UserBlocks(
            store, UserContents(listOf(source)), { AuthorDirectory { ids, _ -> ids.associateWith { AuthorCard("Nick") } } },
            InMemoryFixedWindowRateLimitStore(), TimeProvider.systemUtc(), properties,
        ),
    )

    /** 못 찾은 대상도 센다 - 200 과 404 의 차이로 글을 훑는 시도가 여기서 막힌다 */
    @Test
    fun `limits how often one account asks, counting what was not found`() {
        val limited = controller(UserBlockProperties(rateLimit = UserBlockProperties.BlockRateLimit(capacity = 2)))
        fun status(id: String) = assertFailsWith<ApplicationException> { limited.block(me, BlockRequest("note", id)) }.errorCode.status.value()
        limited.block(me, BlockRequest("note", "1"))
        assertEquals(404, status("missing"))
        assertEquals(429, status("missing"))
        assertEquals(429, status("1"))
        limited.block(signedIn("someone-else"), BlockRequest("note", "1"))
    }

    @Test
    fun `the response names the person but carries no id of theirs`() {
        val json = JsonMapper.builder().findAndAddModules().build().writeValueAsString(controller.block(me, BlockRequest("note", "1")))
        assertTrue("Nick" in json, json)
        assertFalse("secret" in json, json)
    }

    @Test
    fun `refuses empty and oversized fields by name`() {
        val mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(GlobalExceptionHandler()).build()
        fun send(kind: String, id: String) =
            mvc.perform(post("/api/v1/blocks").principal(me).contentType(MediaType.APPLICATION_JSON).content("""{"kind":"$kind","id":"$id"}"""))
        listOf(Triple(" ", "1", "kind"), Triple("k".repeat(65), "1", "kind"), Triple("note", "", "id"), Triple("note", "1".repeat(129), "id")).forEach { (kind, id, field) ->
            send(kind, id).andExpect(status().isBadRequest).andExpect(jsonPath("$.errors[0].field").value(field))
        }
        send("note", "1".repeat(128)).andExpect(status().isOk)
    }

    @Test
    fun `refuses signed-out callers`() {
        val anonymous = AnonymousAuthenticationToken("k", "anonymousUser", listOf(SimpleGrantedAuthority("ROLE_ANONYMOUS")))
        listOf(null, anonymous).forEach { caller ->
            assertEquals(401, assertFailsWith<ApplicationException> { controller.block(caller, BlockRequest("note", "1")) }.errorCode.status.value())
        }
    }
}
