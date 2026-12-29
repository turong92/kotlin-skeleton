package dev.sumin.skeleton.follow.web

import com.jayway.jsonpath.JsonPath
import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore
import dev.sumin.skeleton.follow.Follow
import dev.sumin.skeleton.follow.FollowProperties
import dev.sumin.skeleton.follow.FollowTargets
import dev.sumin.skeleton.follow.Follows
import dev.sumin.skeleton.follow.MemoryFollowStore
import dev.sumin.skeleton.follow.T0
import dev.sumin.skeleton.follow.TestTargets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.springframework.http.MediaType
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/** 로그인해야 한다 · 자기 것만 다룬다 · 계정 id 는 어떤 답에도 없다 */
class FollowControllerTest {
    private val store = MemoryFollowStore()
    private val targets = TestTargets()
    private val mvc = mvc(FollowProperties(maxPerAccount = 3))
    private val me = signedIn("acc_secret")

    private fun signedIn(id: String): Authentication = UsernamePasswordAuthenticationToken.authenticated(id, null, emptyList())

    private fun mvc(properties: FollowProperties): MockMvc {
        val follows = Follows(store, FollowTargets(listOf(targets)), InMemoryFixedWindowRateLimitStore(), TimeProvider { T0 }, properties)
        return MockMvcBuilders.standaloneSetup(FollowController(follows)).setControllerAdvice(GlobalExceptionHandler()).build()
    }

    /** 답은 성공이든 오류든 부른 사람의 계정 id 를 담지 않는다 */
    private fun send(request: MockHttpServletRequestBuilder, body: String? = null, on: MockMvc = mvc, by: Authentication = me): ResultActions =
        on.perform(request.principal(by).also { if (body != null) it.contentType(MediaType.APPLICATION_JSON).content(body) })
            .andExpect { assertFalse("acc_secret" in it.response.contentAsString, it.response.contentAsString) }

    private fun ResultActions.field(name: String) = andExpect(status().isBadRequest).andExpect(jsonPath("$.errors[0].field").value(name))

    @Test
    fun `follows with alerts on, and repeating it changes nothing unless alert is given`() {
        send(put("/api/v1/follows/author/1")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.following").value(true)).andExpect(jsonPath("$.value.alert").value(true)).andExpect(jsonPath("$.value.since").value(T0.toString()))
        send(put("/api/v1/follows/author/1/alert"), """{"on":false}""").andExpect(status().isOk).andExpect(jsonPath("$.value.alert").value(false))
        send(put("/api/v1/follows/author/1"), "{}").andExpect(jsonPath("$.value.alert").value(false))
        send(put("/api/v1/follows/author/1"), """{"alert":true}""").andExpect(jsonPath("$.value.alert").value(true))
        send(put("/api/v1/follows/author/2"), """{"alert":false}""").andExpect(jsonPath("$.value.alert").value(false))
        assertEquals(2, store.rows.size)
    }

    @Test
    fun `a target that is gone cannot be followed or switched on, but can be switched off and unfollowed`() {
        send(put("/api/v1/follows/author/1"))
        targets.hidden += "1"
        send(put("/api/v1/follows/author/1")).andExpect(status().isNotFound)
        send(put("/api/v1/follows/author/1/alert"), """{"on":true}""").andExpect(status().isNotFound)
        send(put("/api/v1/follows/author/1/alert"), """{"on":false}""").andExpect(status().isOk)
        send(delete("/api/v1/follows/author/1")).andExpect(status().isNoContent)
        send(delete("/api/v1/follows/author/1")).andExpect(status().isNoContent)
        assertEquals(0, store.rows.size)
    }

    @Test
    fun `alert without a follow is refused the same way whether or not the target exists`() {
        targets.hidden += "gone"
        listOf("1", "gone").forEach {
            send(put("/api/v1/follows/author/$it/alert"), """{"on":true}""").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("FOLLOW.NOT_FOLLOWING"))
        }
    }

    @Test
    fun `the limit stops new follows only`() {
        (1..3).forEach { send(put("/api/v1/follows/author/$it")).andExpect(status().isOk) }
        send(put("/api/v1/follows/author/4")).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("FOLLOW.LIMIT_REACHED"))
        send(put("/api/v1/follows/author/1"), """{"alert":false}""").andExpect(status().isOk).andExpect(jsonPath("$.value.alert").value(false))
        send(put("/api/v1/follows/author/4"), by = signedIn("another")).andExpect(status().isOk)
    }

    /** 못 찾은 대상도 센다 - 200 과 404 의 차이로 대상을 훑는 시도가 여기서 막힌다 */
    @Test
    fun `limits how often one account asks, counting what was not found`() {
        val limited = mvc(FollowProperties(maxPerAccount = 3, rateLimit = FollowProperties.FollowRateLimit(capacity = 2)))
        targets.hidden += "gone"
        send(put("/api/v1/follows/author/1"), on = limited).andExpect(status().isOk)
        send(put("/api/v1/follows/author/gone"), on = limited).andExpect(status().isNotFound)
        send(put("/api/v1/follows/author/gone"), on = limited).andExpect(status().isTooManyRequests)
        send(put("/api/v1/follows/author/1"), on = limited).andExpect(status().isTooManyRequests)
        send(delete("/api/v1/follows/author/1"), on = limited).andExpect(status().isNoContent)
        send(put("/api/v1/follows/author/1"), on = limited, by = signedIn("another")).andExpect(status().isOk)
    }

    @Test
    fun `names the field that is wrong`() {
        send(put("/api/v1/follows/planet/1")).field("kind")
        send(delete("/api/v1/follows/planet/1")).field("kind")
        send(get("/api/v1/follows/planet")).field("kind")
        send(put("/api/v1/follows/author/${"1".repeat(129)}")).field("id")
        send(put("/api/v1/follows/author/{id}", "a\u0000b")).field("id")
        listOf("1 ", " 1", " ").forEach { send(delete("/api/v1/follows/author/{id}", it)).field("id") }
        send(put("/api/v1/follows/author/1/alert"), "{}").field("on")
        send(get("/api/v1/follows/author?size=0")).field("size")
        send(get("/api/v1/follows/author?size=101")).field("size")
        send(get("/api/v1/follows/author?cursor=nope")).field("cursor")
        send(put("/api/v1/follows/author/{id}", "1".repeat(128))).andExpect(status().isOk)
    }

    /** 대상 id 는 앱이 정한 아무 글자다 - 점 · 콜론 · 한글이 들어도 커서가 된다. 통째로 가려진 쪽에서도 멈추지 않는다 */
    @Test
    fun `the list skips what cannot be seen and the cursor still moves on`() {
        val ids = listOf("가:1", "나.2", "c 3", "d", "e", "f")
        ids.forEachIndexed { i, id -> store.insert(Follow("acc_secret", "author", id, i % 2 == 0, T0.minusSeconds(i / 3L))) }
        store.insert(Follow("another", "author", "x", true, T0))
        targets.hidden += setOf("나.2", "가:1")   // 첫 쪽(같은 시각의 큰 id 둘)이 통째로 가려진다
        val seen = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val request = get("/api/v1/follows/author").param("size", "2").also { if (cursor != null) it.param("cursor", cursor) }
            val json = send(request).andExpect(status().isOk).andReturn().response.getContentAsString(Charsets.UTF_8)
            val values = JsonPath.read<List<Map<String, Any?>>>(json, "$.values")
            values.forEach { assertEquals(setOf("targetId", "alert", "since"), it.keys) }
            if (pages == 0) assertEquals(0, values.size)
            seen += values.map { it.getValue("targetId") as String }
            cursor = JsonPath.read(json, "$.cursor.nextCursor")
            pages++
        } while (cursor != null && pages < 10)
        assertEquals(listOf("c 3", "f", "e", "d"), seen)
        assertEquals(3, pages)
    }

    @Test
    fun `refuses signed-out callers`() {
        val anonymous = AnonymousAuthenticationToken("k", "anonymousUser", listOf(SimpleGrantedAuthority("ROLE_ANONYMOUS")))
        listOf(put("/api/v1/follows/author/1"), delete("/api/v1/follows/author/1"), get("/api/v1/follows/author")).forEach {
            send(it, by = anonymous).andExpect(status().isUnauthorized)
        }
        send(put("/api/v1/follows/author/1/alert"), """{"on":true}""", by = anonymous).andExpect(status().isUnauthorized)
        mvc.perform(get("/api/v1/follows/author")).andExpect(status().isUnauthorized)
    }
}
