package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.abuse.AccountAlertAutoConfiguration
import dev.sumin.skeleton.account.abuse.AccountCaptchaAutoConfiguration
import dev.sumin.skeleton.account.events.AccountEvent
import dev.sumin.skeleton.account.events.AccountEventListener
import dev.sumin.skeleton.account.events.AccountEventType
import dev.sumin.skeleton.account.mail.AccountMailAutoConfiguration
import jakarta.servlet.http.Cookie
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/** 가입 출처 — 쿠키 읽기 · 거르기 · 가입 사건 듣는 쪽 · 스위치 */
@ExtendWith(OutputCaptureExtension::class)
class SignupSourceTest {
    private val at = Instant.parse("2026-12-29T00:00:00Z")

    private class MemoryStore : SignupSourceStore {
        val rows = linkedMapOf<String, SignupSource>()
        override fun saveIfAbsent(accountId: String, source: SignupSource, at: Instant): Boolean = rows.putIfAbsent(accountId, source) == null
        override fun find(accountId: String): SignupSource? = rows[accountId]
    }

    private fun signUp(id: String = "acc_1", detail: Map<String, String> = mapOf("method" to "password")) =
        AccountEvent(AccountEventType.SIGN_UP, id, at, "203.0.113.7", detail)

    @AfterTest fun reset() = RequestContextHolder.resetRequestAttributes()

    @Test
    fun `utm three and the referrer host are kept, lowercased, with www stripped`() {
        assertEquals(
            SignupSource("newsletter", "email", "spring_sale-2027", "news.example.com"),
            SignupSourceCookie.parse("v=1&utm_source=NewsLetter&utm_medium=Email&utm_campaign=Spring_Sale-2027&ref=WWW.News.Example.com"),
        )
    }

    @Test
    fun `source falls back to the referrer host and then to direct`() {
        assertEquals(SignupSource("search.example.org", null, null, "search.example.org"), SignupSourceCookie.parse("v=1&ref=search.example.org"))
        assertEquals(SignupSource(SignupSource.DIRECT, null, null, null), SignupSourceCookie.parse("v=1"))
    }

    @Test
    fun `values that are too long or have characters outside a-z 0-9 dash underscore dot are dropped one by one`() {
        val long = "a".repeat(SignupSourceCookie.MAX_VALUE + 1)
        assertEquals(
            SignupSource("ok", null, null, null),
            SignupSourceCookie.parse("v=1&utm_source=ok&utm_medium=$long&utm_campaign=%EB%B4%84%20sale&ref=news.example.com%2Fpath%3Fq%3D1"),
        )
        assertEquals(SignupSource("a".repeat(SignupSourceCookie.MAX_VALUE), null, null, null), SignupSourceCookie.parse("v=1&utm_source=${"a".repeat(SignupSourceCookie.MAX_VALUE)}"))
        assertNull(SignupSourceCookie.parse("v=1&ref=news.example.com:8443")!!.referrerHost)
    }

    @Test
    fun `click ids and unknown keys are never read`() {
        assertEquals(SignupSource("ads", "cpc", null, null), SignupSourceCookie.parse("v=1&utm_source=ads&utm_medium=cpc&gclid=abc123&fbclid=xyz&email=a%40b.c"))
    }

    @Test
    fun `a broken unknown key does not throw the cookie away`() {
        assertEquals(SignupSource("ads", null, null, null), SignupSourceCookie.parse("v=1&utm_source=ads&fbclid=%E0%A4"))
    }

    @Test
    fun `missing, oversized, unknown-version or undecodable cookies are unknown, not direct`() {
        assertNull(SignupSourceCookie.parse(null))
        assertNull(SignupSourceCookie.parse(""))
        assertNull(SignupSourceCookie.parse("utm_source=ads"), "no version")
        assertNull(SignupSourceCookie.parse("v=2&utm_source=ads"))
        assertNull(SignupSourceCookie.parse("v=1&utm_source=%E0%A4"), "broken percent-encoding")
        assertNull(SignupSourceCookie.parse("v=1&utm_source=" + "a".repeat(SignupSourceCookie.MAX_COOKIE)))
    }

    @Test
    fun `the cookie is read from the current request`() {
        val request = MockHttpServletRequest().apply { setCookies(Cookie("other", "x"), Cookie(SignupSourceCookie.NAME, "v=1&utm_source=ads")) }
        RequestContextHolder.setRequestAttributes(ServletRequestAttributes(request))
        assertEquals("v=1&utm_source=ads", SignupSourceCookie.fromCurrentRequest())
        RequestContextHolder.resetRequestAttributes()
        assertNull(SignupSourceCookie.fromCurrentRequest(), "no request (seed at start-up, jobs)")
    }

    @Test
    fun `a sign-up with the cookie stores one row, and the first value wins`() {
        val store = MemoryStore()
        var cookie: String? = "v=1&utm_source=ads&utm_medium=cpc"
        val listener = SignupSourceListener(store) { cookie }
        listener.on(signUp(detail = mapOf("method" to "google")))
        cookie = "v=1&utm_source=later"
        listener.on(signUp())
        assertEquals(mapOf("acc_1" to SignupSource("ads", "cpc", null, null)), store.rows)
    }

    @Test
    fun `no cookie, a broken cookie, a seed account, an operator-made account or another event leave no row`() {
        val store = MemoryStore()
        var cookie: String? = null
        val listener = SignupSourceListener(store) { cookie }
        listener.on(signUp("a1"))
        cookie = "garbage"
        listener.on(signUp("a2"))
        cookie = "v=1&utm_source=ads"
        listener.on(signUp("a3", mapOf("method" to "password", "seed" to "true")))
        listener.on(AccountEvent(AccountEventType.ACCOUNT_CREATED_BY_ADMIN, "a4", at, detail = mapOf("by" to "boss")))
        listener.on(AccountEvent(AccountEventType.LOGIN_SUCCESS, "a5", at))
        listener.on(AccountEvent(AccountEventType.SIGN_UP, null, at))
        assertTrue(store.rows.isEmpty(), store.rows.toString())
    }

    private val runner = ApplicationContextRunner().withConfiguration(
        AutoConfigurations.of(AccountMailAutoConfiguration::class.java, AccountCaptchaAutoConfiguration::class.java, AccountAlertAutoConfiguration::class.java, AccountAutoConfiguration::class.java),
    ).withPropertyValues("skeleton.account.password.bcrypt-strength=4").withBean(SignupSourceStore::class.java, { MemoryStore() })

    @Test
    fun `switch off (the default) registers no listener, so nothing reads the cookie`() {
        runner.run { ctx -> assertTrue(ctx.getBeansOfType(AccountEventListener::class.java).values.none { it is SignupSourceListener }) }
    }

    @Test
    fun `switch on without a store registers no listener and warns once at startup`(output: CapturedOutput) {
        ApplicationContextRunner().withConfiguration(
            AutoConfigurations.of(AccountMailAutoConfiguration::class.java, AccountCaptchaAutoConfiguration::class.java, AccountAlertAutoConfiguration::class.java, AccountAutoConfiguration::class.java),
        ).withPropertyValues("skeleton.account.password.bcrypt-strength=4", "skeleton.account.signup-source.enabled=true").run { ctx ->
            assertTrue(ctx.getBeansOfType(AccountEventListener::class.java).values.none { it is SignupSourceListener })
        }
        assertEquals(1, Regex("skeleton.account.signup-source.enabled is on but no SignupSourceStore").findAll(output.out).count())
    }

    @Test
    fun `switch on with a store registers the listener`() {
        runner.withPropertyValues("skeleton.account.signup-source.enabled=true").run { ctx ->
            assertEquals(1, ctx.getBeansOfType(AccountEventListener::class.java).values.count { it is SignupSourceListener })
        }
    }
}
