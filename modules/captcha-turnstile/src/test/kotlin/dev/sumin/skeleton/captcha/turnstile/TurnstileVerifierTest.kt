package dev.sumin.skeleton.captcha.turnstile

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.http.ExternalHttpRequestSpec
import dev.sumin.skeleton.common.http.ExternalHttpTimeoutException
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import reactor.core.publisher.Mono

class TurnstileVerifierTest {
    /** postForm 만 기록하는 가짜 ExternalHttpClient */
    private class FakeHttp(private val reply: (Int) -> TurnstileSiteverifyResponse) : ExternalHttpClient {
        var lastForm: Map<String, String>? = null
        var lastPath: String? = null
        var calls = 0
        val forms = mutableListOf<Map<String, String>>()

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> postForm(clientName: String, path: String, form: Map<String, String>, responseType: Class<T>, customize: ExternalHttpRequestSpec.() -> Unit): Mono<T> {
            lastForm = form; lastPath = path; forms += form
            val n = ++calls
            return Mono.fromCallable { reply(n) as T }
        }
        override fun <T : Any> get(clientName: String, path: String, responseType: Class<T>, customize: ExternalHttpRequestSpec.() -> Unit): Mono<T> = TODO()
        override fun <T : Any> post(clientName: String, path: String, body: Any?, responseType: Class<T>, customize: ExternalHttpRequestSpec.() -> Unit): Mono<T> = TODO()
        override fun <T : Any> put(clientName: String, path: String, body: Any?, responseType: Class<T>, customize: ExternalHttpRequestSpec.() -> Unit): Mono<T> = TODO()
        override fun <T : Any> patch(clientName: String, path: String, body: Any?, responseType: Class<T>, customize: ExternalHttpRequestSpec.() -> Unit): Mono<T> = TODO()
        override fun <T : Any> delete(clientName: String, path: String, responseType: Class<T>, customize: ExternalHttpRequestSpec.() -> Unit): Mono<T> = TODO()
    }

    private val props = TurnstileProperties(enabled = true, secretKey = "sk", expectedHostname = "acme.example.com")

    @Test
    fun `secret, response, remoteip 를 form 으로 보내고 success 를 돌려준다`() {
        val http = FakeHttp { _ -> TurnstileSiteverifyResponse(success = true, hostname = "acme.example.com", action = "submit") }
        val result = TurnstileVerifier(http, props).verify("tok", "1.2.3.4")
        assertTrue(result.success)
        assertEquals(mapOf("secret" to "sk", "response" to "tok", "remoteip" to "1.2.3.4"), http.lastForm!!.minus("idempotency_key"))
        java.util.UUID.fromString(http.lastForm!!["idempotency_key"])
        assertEquals(props.siteverifyUrl, http.lastPath)
    }

    @Test
    fun `hostname 이 다르면 실패, 토큰 없으면 호출 없이 실패, 네트워크 오류는 internal-error`() {
        val wrongHost = FakeHttp { _ -> TurnstileSiteverifyResponse(success = true, hostname = "evil.example.com") }
        assertEquals(listOf("hostname-mismatch"), TurnstileVerifier(wrongHost, props).verify("tok").errorCodes)

        val untouched = FakeHttp { _ -> error("must not be called") }
        val missing = TurnstileVerifier(untouched, props).verify("")
        assertFalse(missing.success)
        assertEquals(listOf("missing-input-response"), missing.errorCodes)
        assertEquals(null, untouched.lastForm)

        val down = FakeHttp { _ -> throw IllegalStateException("timeout") }
        assertEquals(listOf("internal-error"), TurnstileVerifier(down, props).verify("tok").errorCodes)
        assertEquals(1, down.calls, "연결 끊김이 아닌 오류는 다시 부르지 않는다")
    }

    @Test
    fun `연결 끊김은 같은 idempotency_key 로 한 번만 다시 — 또 끊기면 internal-error`() {
        val reset = FakeHttp { if (it == 1) throw java.io.UncheckedIOException(java.io.IOException("Connection reset")) else TurnstileSiteverifyResponse(success = true, hostname = "acme.example.com") }
        assertTrue(TurnstileVerifier(reset, props).verify("tok").success)
        assertEquals(2, reset.calls)
        assertEquals(reset.forms[0]["idempotency_key"], reset.forms[1]["idempotency_key"])

        val alwaysReset = FakeHttp { _ -> throw java.io.UncheckedIOException(java.io.IOException("Connection reset")) }
        assertEquals(listOf("internal-error"), TurnstileVerifier(alwaysReset, props).verify("tok").errorCodes)
        assertEquals(2, alwaysReset.calls)
    }

    @Test
    fun `연결 타임아웃은 원인이 IOException 이어도 다시 부르지 않는다`() {
        val timedOut = FakeHttp { _ ->
            throw ExternalHttpTimeoutException("turnstile", "POST", URI.create(props.siteverifyUrl), java.net.ConnectException("connection timed out"))
        }
        assertEquals(listOf("internal-error"), TurnstileVerifier(timedOut, props).verify("tok").errorCodes)
        assertEquals(1, timedOut.calls)
    }

    @Test
    fun `다시 부른 것도 실패하면 두 번째 예외도 로그에 남긴다`() {
        val http = FakeHttp { throw java.io.UncheckedIOException(java.io.IOException(if (it == 1) "first-reset" else "second-refused")) }
        val logger = LoggerFactory.getLogger(TurnstileVerifier::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            TurnstileVerifier(http, props).verify("tok")
        } finally {
            logger.detachAppender(appender)
        }
        val warnings = appender.list.filter { it.level == Level.WARN }.joinToString("\n") { it.formattedMessage }
        assertTrue("first-reset" in warnings && "second-refused" in warnings, warnings)
    }
}
