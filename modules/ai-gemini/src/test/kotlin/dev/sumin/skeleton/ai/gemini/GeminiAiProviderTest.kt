package dev.sumin.skeleton.ai.gemini

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.ai.AiAutoConfiguration
import dev.sumin.skeleton.ai.AiClient
import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiPart
import dev.sumin.skeleton.ai.AiRequest
import dev.sumin.skeleton.ai.AiResult
import dev.sumin.skeleton.ai.AiTokens
import dev.sumin.skeleton.common.http.OutboundHttpAutoConfiguration
import java.net.InetSocketAddress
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
import org.assertj.core.api.Assertions.assertThat
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper

/** 가짜 서버(127.0.0.1)로만 시험한다 — 실제 Gemini 는 부르지 않는다 */
class GeminiAiProviderTest {
    private val mapper = jacksonObjectMapper()
    private lateinit var server: HttpServer
    private val threads = Executors.newCachedThreadPool()
    private val requests = AtomicInteger()
    private var path = ""
    private var key: String? = null
    private lateinit var sent: JsonNode

    @Volatile
    private var reply: Pair<Int, String> = 200 to ok()

    @Volatile
    private var delayMs = 0L

    private val request = AiRequest(
        purpose = "inquiry-reply",
        system = "SYSTEM-SECRET",
        parts = listOf(AiPart.Text("USER-SECRET"), AiPart.Image("image/png", byteArrayOf(1, 2, 3))),
        schema = mapOf("type" to "object", "properties" to mapOf("a" to mapOf("type" to listOf("string", "null")))),
        maxOutputTokens = 1500,
        temperature = 0.2,
    )

    @BeforeTest
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            path = exchange.requestURI.toString()
            key = exchange.requestHeaders.getFirst("x-goog-api-key")
            sent = mapper.readTree(exchange.requestBody.readBytes())
            Thread.sleep(delayMs)
            val bytes = reply.second.toByteArray()
            runCatching {
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(reply.first, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
            exchange.close()
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun ok(text: String = """{\"a\":\"ANSWER-SECRET\"}""", finish: String = "STOP") = """
        {"candidates":[{"content":{"parts":[{"text":"생각","thought":true},{"text":"$text"}]},"finishReason":"$finish"}],
         "usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":5,"thoughtsTokenCount":2},"modelVersion":"gemini-x-001"}
    """.trimIndent()

    private fun runner(vararg properties: String) = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(OutboundHttpAutoConfiguration::class.java, GeminiAiAutoConfiguration::class.java, AiAutoConfiguration::class.java))
        .withPropertyValues("skeleton.ai-gemini.base-url=http://127.0.0.1:${server.address.port}/", *properties)

    private fun ask(vararg properties: String, request: AiRequest = this.request): AiResult {
        lateinit var result: AiResult
        runner("skeleton.ai-gemini.api-key=KEY-SECRET", "skeleton.ai-gemini.model=gemini-x", *properties)
            .run { result = it.getBean(AiClient::class.java).answer(request) }
        return result
    }

    private fun failure(result: AiResult) = assertIs<AiResult.Failure>(result)

    @Test
    fun `asks for json with the documented body and reads the answer`() {
        val success = assertIs<AiResult.Success>(ask())

        assertEquals("ANSWER-SECRET", success.json.path("a").asString())
        assertEquals("gemini-x-001", success.model)
        assertEquals(AiTokens(10, 7), success.tokens, "생각 토큰도 출력으로 청구된다")
        assertEquals("/v1beta/models/gemini-x:generateContent", path)
        assertEquals("KEY-SECRET", key)
        val expected = """
            {"systemInstruction":{"parts":[{"text":"SYSTEM-SECRET"}]},
             "contents":[{"role":"user","parts":[{"text":"USER-SECRET"},{"inlineData":{"mimeType":"image/png","data":"AQID"}}]}],
             "generationConfig":{"maxOutputTokens":1500,"responseMimeType":"application/json",
               "responseJsonSchema":{"type":"object","properties":{"a":{"type":["string","null"]}}},"temperature":0.2}}
        """
        assertEquals(mapper.readTree(expected), sent)
    }

    @Test
    fun `optional settings are sent only when given`() {
        val plain = AiRequest("translate", "s", listOf(AiPart.Text("t")), mapOf("type" to "object"), 10)
        ask(request = plain)
        assertFalse(sent.path("generationConfig").has("temperature"))
        assertFalse(sent.path("generationConfig").has("thinkingConfig"))
        ask("skeleton.ai-gemini.thinking-level=minimal", request = plain)
        assertEquals("minimal", sent.at("/generationConfig/thinkingConfig/thinkingLevel").asString())
    }

    @Test
    fun `each way of stopping has its own name and keeps the paid tokens`() {
        val expected = mapOf(
            "MAX_TOKENS" to AiFailureKind.TRUNCATED,
            "SAFETY" to AiFailureKind.REFUSED,
            "PROHIBITED_CONTENT" to AiFailureKind.REFUSED,
            "RECITATION" to AiFailureKind.REFUSED,
            "MALFORMED_RESPONSE" to AiFailureKind.BAD_SHAPE,
        )
        for ((finish, kind) in expected) {
            reply = 200 to ok(finish = finish)
            val failure = failure(ask())
            assertEquals(kind, failure.kind, finish)
            assertEquals(AiTokens(10, 7), failure.tokens)
        }
        reply = 200 to """{"promptFeedback":{"blockReason":"SAFETY"},"usageMetadata":{"promptTokenCount":10}}"""
        assertEquals(AiFailureKind.REFUSED, failure(ask()).kind)
        reply = 200 to "{}"
        assertEquals(AiFailureKind.BAD_SHAPE, failure(ask()).kind)
        reply = 200 to ok(text = "sorry")
        assertEquals(AiFailureKind.BAD_SHAPE, failure(ask()).kind)
    }

    @Test
    fun `status, slow and oversized answers become named failures after one request`() {
        reply = 503 to """{"error":{"message":"PROVIDER-SECRET"}}"""
        val status = failure(ask())
        assertEquals(AiFailureKind.HTTP_STATUS to 503, status.kind to status.status)
        reply = 200 to ok(text = "x".repeat(5_000))
        assertEquals(AiFailureKind.TOO_LARGE, failure(ask("skeleton.ai-gemini.max-response-size=1KB")).kind)
        delayMs = 2_000
        assertEquals(AiFailureKind.TIMEOUT, failure(ask("skeleton.ai-gemini.timeout=300ms")).kind)
        assertEquals(3, requests.get())
    }

    @Test
    fun `without a key the app starts, nothing is sent and the answer is disabled`() {
        runner().run { context ->
            assertThat(context).hasNotFailed()
            val client = context.getBean(AiClient::class.java)
            assertFalse(client.available(request.purpose))
            assertEquals(AiFailureKind.DISABLED, failure(client.answer(request)).kind)
        }
        assertEquals(0, requests.get())
    }

    @Test
    fun `a key without a model stops the start and names the setting - not the key`() {
        runner("skeleton.ai-gemini.api-key=KEY-SECRET").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai-gemini.model").hasMessageNotContaining("KEY-SECRET")
        }
    }

    @Test
    fun `a request may bring its own time limit - shorter or longer than the setting`() {
        fun limited(timeout: Duration) = AiRequest("translate", "s", listOf(AiPart.Text("t")), mapOf("type" to "object"), 10, timeout = timeout)
        delayMs = 1_000
        assertEquals(AiFailureKind.TIMEOUT, failure(ask(request = limited(Duration.ofMillis(300)))).kind)
        assertIs<AiResult.Success>(ask("skeleton.ai-gemini.timeout=300ms", request = limited(Duration.ofSeconds(10))))
    }

    @Test
    fun `a key with a plain http address stops the start - the key would travel unencrypted`() {
        val plain = "skeleton.ai-gemini.base-url=http://ai.example.com"
        runner("skeleton.ai-gemini.api-key=KEY-SECRET", "skeleton.ai-gemini.model=gemini-x", plain).run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai-gemini.base-url").hasMessageNotContaining("KEY-SECRET")
        }
        runner(plain).run { assertThat(it).hasNotFailed() }
    }

    @Test
    fun `neither logs nor the printed settings carry the prompt, the key or the answer`() {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val before = root.level
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(appender)
        root.level = Level.DEBUG
        try {
            ask()
            reply = 400 to """{"error":{"message":"PROVIDER-SECRET"}}"""
            ask()
        } finally {
            root.level = before
            root.detachAppender(appender)
        }
        val lines = appender.list.toList().map { "${it.loggerName} ${it.formattedMessage} ${it.throwableProxy?.message.orEmpty()}" } +
            GeminiAiProperties(apiKey = "KEY-SECRET").toString()
        assertTrue(lines.size > 2)
        assertEquals(emptyList(), lines.filter { "-SECRET" in it })
    }
}
