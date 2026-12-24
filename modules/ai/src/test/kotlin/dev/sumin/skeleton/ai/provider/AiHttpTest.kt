package dev.sumin.skeleton.ai.provider

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiResult
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.http.ExternalHttpClientCustomizer
import dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.util.unit.DataSize

/** 어댑터 둘이 같이 쓰는 호출부 — 가짜 서버(127.0.0.1)로만 시험한다 */
class AiHttpTest {
    private lateinit var server: HttpServer
    private val threads = Executors.newCachedThreadPool()
    private val requests = AtomicInteger()
    private var lastBody = ""
    private var lastKey: String? = null

    @Volatile
    private var respond: (HttpExchange) -> Unit = { it.answer(200, "{}") }

    @BeforeTest
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            lastBody = exchange.requestBody.readBytes().decodeToString()
            lastKey = exchange.requestHeaders.getFirst("x-key")
            runCatching { respond(exchange) }
            exchange.close()
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun HttpExchange.answer(status: Int, body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun call(
        url: String = "http://127.0.0.1:${server.address.port}/v1/ask",
        timeout: Duration = Duration.ofSeconds(10),
        maxResponseSize: DataSize = DataSize.ofKilobytes(64),
        vararg properties: String,
    ): AiResult {
        lateinit var result: AiResult
        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OutboundHttpAutoConfiguration::class.java))
            .withPropertyValues(*properties)
            .withBean(ExternalHttpClientCustomizer::class.java, { AiHttpClientCustomizer("ai-test", timeout, maxResponseSize) })
            .run { context ->
                val http = AiHttp(context.getBean(ExternalHttpClient::class.java), "ai-test", timeout)
                result = http.post(url, mapOf("x-key" to "KEY-SECRET"), mapOf("prompt" to "PROMPT-SECRET")) { reply ->
                    AiHttp.success(reply.path("text").asString(""), "m-1", AiTokens(3, 4))
                }
            }
        return result
    }

    private fun kindOf(result: AiResult) = assertIs<AiResult.Failure>(result).kind

    @Test
    fun `sends the json with the key in a header and reads the object`() {
        respond = { it.answer(200, """{"text":"{\"a\":1}"}""") }
        val success = assertIs<AiResult.Success>(call())
        assertEquals(1, success.json.path("a").asInt())
        assertEquals(AiTokens(3, 4), success.tokens)
        assertEquals("""{"prompt":"PROMPT-SECRET"}""", lastBody)
        assertEquals("KEY-SECRET", lastKey)
    }

    @Test
    fun `text that is not one json object is a bad shape and keeps the paid tokens`() {
        for (text in listOf("hello", "[1]", "", """{\"a\":1} trailing""", "{\\\"a\\\":")) {
            respond = { it.answer(200, """{"text":"$text"}""") }
            val failure = assertIs<AiResult.Failure>(call())
            assertEquals(AiFailureKind.BAD_SHAPE, failure.kind, text)
            assertEquals(AiTokens(3, 4), failure.tokens)
            assertEquals("m-1", failure.model)
        }
    }

    @Test
    fun `a reply that is not json or is empty is a bad shape`() {
        for (body in listOf("<html>", "")) {
            respond = { it.answer(200, body) }
            assertEquals(AiFailureKind.BAD_SHAPE, kindOf(call()), body)
        }
    }

    @Test
    fun `an error status keeps the number only`() {
        respond = { it.answer(429, """{"error":"PROVIDER-SECRET"}""") }
        val failure = assertIs<AiResult.Failure>(call())
        assertEquals(AiFailureKind.HTTP_STATUS, failure.kind)
        assertEquals(429, failure.status)
        assertTrue(failure.retryable)
        assertFalse(failure.toString().contains("PROVIDER-SECRET"))
        assertEquals(1, requests.get())
    }

    @Test
    fun `an error status with a huge body is still that status`() {
        respond = { it.answer(400, "x".repeat(200_000)) }
        assertEquals(400, assertIs<AiResult.Failure>(call()).status)
    }

    @Test
    fun `a redirect is not followed`() {
        respond = {
            it.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/other")
            it.answer(302, "{}")
        }
        assertEquals(302, assertIs<AiResult.Failure>(call()).status)
        assertEquals(1, requests.get())
    }

    @Test
    fun `an answer over the limit is dropped`() {
        respond = { it.answer(200, """{"text":"${"x".repeat(5_000)}"}""") }
        assertEquals(AiFailureKind.TOO_LARGE, kindOf(call(maxResponseSize = DataSize.ofKilobytes(1))))
    }

    @Test
    fun `a slow answer times out once`() {
        respond = {
            Thread.sleep(3_000)
            it.answer(200, "{}")
        }
        val started = System.nanoTime()
        assertEquals(AiFailureKind.TIMEOUT, kindOf(call(timeout = Duration.ofMillis(300))))
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofMillis(2_900))
        assertEquals(1, requests.get())
    }

    @Test
    fun `an answer that drips slowly is cut at the total limit`() {
        respond = {
            it.sendResponseHeaders(200, 0)
            repeat(30) { _ ->
                it.responseBody.write(' '.code)
                it.responseBody.flush()
                Thread.sleep(100)
            }
        }
        assertEquals(AiFailureKind.TIMEOUT, kindOf(call(timeout = Duration.ofMillis(500))))
    }

    @Test
    fun `the common response timeout does not cut a longer ai limit`() {
        respond = {
            Thread.sleep(700)
            it.answer(200, """{"text":"{}"}""")
        }
        assertIs<AiResult.Success>(call(properties = arrayOf("skeleton.http.default-response-timeout=200ms")))
    }

    @Test
    fun `nobody listening is a network failure`() {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertEquals(AiFailureKind.NETWORK, kindOf(call(url = "http://127.0.0.1:$port/")))
    }

    /** 끊긴 연결에서 클라이언트가 스스로 다시 보내면 돈이 두 번 든다 */
    @Test
    fun `a dropped connection is not sent again`() {
        val seen = AtomicInteger()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { socket ->
            threads.execute {
                while (!socket.isClosed) {
                    val connection = runCatching { socket.accept() }.getOrNull() ?: break
                    connection.getInputStream().read(ByteArray(8_192))
                    seen.incrementAndGet()
                    connection.close()
                }
            }
            assertEquals(AiFailureKind.NETWORK, kindOf(call(url = "http://127.0.0.1:${socket.localPort}/")))
            Thread.sleep(200)
        }
        assertEquals(1, seen.get())
    }

    @Test
    fun `no log line carries the prompt, the key, the answer or the provider error - even at debug`() {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val before = root.level
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(appender)
        root.level = Level.DEBUG
        try {
            respond = { it.answer(200, """{"text":"{\"a\":\"ANSWER-SECRET\"}"}""") }
            call()
            respond = { it.answer(400, """{"error":"PROVIDER-SECRET"}""") }
            call()
        } finally {
            root.level = before
            root.detachAppender(appender)
        }
        val lines = appender.list.toList().map { "${it.loggerName} ${it.formattedMessage} ${it.throwableProxy?.message.orEmpty()}" }
        assertTrue(lines.any { it.contains("External HTTP POST ai-test") }, "완료 로그는 남는다")
        assertEquals(emptyList(), lines.filter { line -> listOf("PROMPT-SECRET", "KEY-SECRET", "ANSWER-SECRET", "PROVIDER-SECRET").any { it in line } })
    }
}
