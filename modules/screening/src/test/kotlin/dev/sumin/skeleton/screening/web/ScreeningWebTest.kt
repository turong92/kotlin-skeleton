package dev.sumin.skeleton.screening.web

import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.screening.FakeScreeningStore
import dev.sumin.skeleton.screening.MutableTime
import dev.sumin.skeleton.screening.ScreeningStore
import dev.sumin.skeleton.screeningtest.ScreeningWebTestApplication
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@TestConfiguration(proxyBeanMethods = false)
class ScreeningTestBeans {
    @Bean fun store(): ScreeningStore = FakeScreeningStore()
    @Bean fun time(): TimeProvider = MutableTime()
    @Bean fun access(): OperatorAccess = object : OperatorAccess {
        override fun permissionsOf(ref: OperatorRef): Set<String> = GRANTS[ref.accountId] ?: emptySet()
    }
    @Bean fun audit(): OperatorAuditLog = OperatorAuditLog { ACTIONS += it }

    companion object {
        val GRANTS = ConcurrentHashMap<String, Set<String>>()
        val ACTIONS = CopyOnWriteArrayList<OperatorAction>()
    }
}

/** 운영자 경로 - 권한(익명 401 · 없음 403) · 길이 밖 400 · 고치면 기록이 남음 · 거절 목록 커서. 저장소만 가짜, 요청은 진짜 MVC 를 지난다 */
@SpringBootTest(classes = [ScreeningWebTestApplication::class], properties = ["skeleton.screening.enabled=true", "skeleton.screening.admin.enabled=true"])
@AutoConfigureMockMvc
@Import(ScreeningTestBeans::class)
class ScreeningWebTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var store: ScreeningStore

    private val op = TestingAuthenticationToken("acc_op", "n/a", "ROLE_USER")
    private val viewer = TestingAuthenticationToken("acc_view", "n/a", "ROLE_USER")
    private val base = "/api/v1/admin/screening"

    @BeforeEach
    fun reset() {
        ScreeningTestBeans.GRANTS["acc_op"] = setOf("screening.read", "screening.manage")
        ScreeningTestBeans.GRANTS["acc_view"] = setOf("screening.read")
        ScreeningTestBeans.ACTIONS.clear()
        val fake = store as FakeScreeningStore
        fake.terms.clear()
        fake.rejections.clear()
    }

    private fun add(term: String, auth: TestingAuthenticationToken? = op) =
        mvc.perform(post("$base/terms").apply { auth?.let { principal(it) } }.contentType(MediaType.APPLICATION_JSON).content("""{"kind":"block","term":"$term"}"""))

    @Test
    fun `anonymous is 401, a viewer cannot change (403) but can read, an operator adds and removes with a record`() {
        add("새말", null).andExpect(status().isUnauthorized)
        add("새말", viewer).andExpect(status().isForbidden)
        add("새 말").andExpect(status().isOk).andExpect(jsonPath("$.value.normalized").value("새말"))
        mvc.perform(get("$base/terms").principal(viewer)).andExpect(status().isOk).andExpect(jsonPath("$.values[0].term").value("새 말"))
        mvc.perform(delete("$base/terms").param("kind", "block").param("term", "새말").principal(viewer)).andExpect(status().isForbidden)
        mvc.perform(delete("$base/terms").param("kind", "block").param("term", "새말").principal(op)).andExpect(status().isNoContent)
        mvc.perform(delete("$base/terms").param("kind", "block").param("term", "새말").principal(op)).andExpect(status().isNotFound)
        assertEquals(listOf("screening.term.added", "screening.term.removed"), ScreeningTestBeans.ACTIONS.map { it.action })
    }

    @Test
    fun `a term outside the length is 400`() {
        add("가").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        add("가".repeat(51)).andExpect(status().isBadRequest)
    }

    @Test
    fun `rejections come newest first with a cursor and stats are bounded`() {
        val t = java.time.Instant.parse("2026-12-03T09:00:00Z")
        repeat(3) { (store as FakeScreeningStore).addRejection("r$it", "x", t.plusSeconds(it.toLong())) }
        val first = mvc.perform(get("$base/rejections").param("size", "2").principal(viewer)).andExpect(status().isOk)
            .andExpect(jsonPath("$.values[0].ref").value("r2")).andExpect(jsonPath("$.cursor.hasNext").value(true)).andReturn()
        val next = com.jayway.jsonpath.JsonPath.read<String>(first.response.contentAsString, "$.cursor.nextCursor")
        mvc.perform(get("$base/rejections").param("size", "2").param("cursor", next).principal(viewer)).andExpect(status().isOk)
            .andExpect(jsonPath("$.values[0].ref").value("r0")).andExpect(jsonPath("$.cursor.hasNext").value(false))
        mvc.perform(get("$base/rejections").param("cursor", "bad").principal(viewer)).andExpect(status().isBadRequest)
        mvc.perform(get("$base/stats").param("days", "91").principal(viewer)).andExpect(status().isBadRequest)
        mvc.perform(get("$base/stats").principal(viewer)).andExpect(status().isOk)
    }
}
