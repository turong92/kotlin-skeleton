package dev.sumin.skeleton.ai.anthropic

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

/** 가짜 서버(127.0.0.1)로만 시험한다 — 실제 Anthropic 은 부르지 않는다 */
class AnthropicAiProviderTest {
    private val mapper = jacksonObjectMapper()
    private lateinit var server: HttpServer
    private val threads = Executors.newCachedThreadPool()
    private val requests = AtomicInteger()
    private var path = ""
    private var key: String? = null
    private var version: String? = null
    private lateinit var sent: JsonNode

    @Volatile
    private var reply: Pair<Int, String> = 200 to ok()

    @Volatile
    private var delayMs = 0L

    private val request = AiRequest(
        purpose = "effect-suggest",
        system = "SYSTEM-SECRET",
        parts = listOf(AiPart.Text("USER-SECRET"), AiPart.Image("image/png", byteArrayOf(1, 2, 3))),
        schema = mapOf("type" to "object", "additionalProperties" to false),
        maxOutputTokens = 4096,
        temperature = 0.2,
    )

    @BeforeTest
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            path = exchange.requestURI.toString()
            key = exchange.requestHeaders.getFirst("x-api-key")
            version = exchange.requestHeaders.getFirst("anthropic-version")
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

    private fun ok(text: String = """{\"a\":\"ANSWER-SECRET\"}""", stop: String = "end_turn") = """
        {"type":"message","model":"claude-x-001","stop_reason":"$stop","usage":{"input_tokens":10,"output_tokens":7},
         "content":[{"type":"thinking","thinking":"","signature":"s"},{"type":"text","text":"$text"}]}
    """.trimIndent()

    private fun runner(vararg properties: String) = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(OutboundHttpAutoConfiguration::class.java, AnthropicAiAutoConfiguration::class.java, AiAutoConfiguration::class.java))
        .withPropertyValues("skeleton.ai-anthropic.base-url=http://127.0.0.1:${server.address.port}/", *properties)

    private fun ask(vararg properties: String): AiResult {
        lateinit var result: AiResult
        runner("skeleton.ai-anthropic.api-key=KEY-SECRET", "skeleton.ai-anthropic.model=claude-x", *properties)
            .run { result = it.getBean(AiClient::class.java).answer(request) }
        return result
    }

    private fun failure(result: AiResult) = assertIs<AiResult.Failure>(result)

    @Test
    fun `asks for json with the documented body and reads the text block`() {
        val success = assertIs<AiResult.Success>(ask())

        assertEquals("ANSWER-SECRET", success.json.path("a").asString())
        assertEquals("claude-x-001", success.model)
        assertEquals(AiTokens(10, 7), success.tokens)
        assertEquals("/v1/messages", path)
        assertEquals("KEY-SECRET", key)
        assertEquals("2026-10-21", version)
        // 온도는 보내지 않는다 — 이 API 버전은 모든 모델에서 400 으로 답한다
        val expected = """
            {"model":"claude-x","max_tokens":4096,"system":"SYSTEM-SECRET",
             "messages":[{"role":"user","content":[{"type":"text","text":"USER-SECRET"},
               {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AQID"}}]}],
             "output_config":{"format":{"type":"json_schema","schema":{"type":"object","additionalProperties":false}}}}
        """
        assertEquals(mapper.readTree(expected), sent)
    }

    @Test
    fun `effort is sent only when set`() {
        ask("skeleton.ai-anthropic.effort=low")
        assertEquals("low", sent.at("/output_config/effort").asString())
    }

    @Test
    fun `each way of stopping has its own name and keeps the paid tokens`() {
        val expected = mapOf(
            "max_tokens" to AiFailureKind.TRUNCATED,
            "model_context_window_exceeded" to AiFailureKind.TRUNCATED,
            "refusal" to AiFailureKind.REFUSED,
            "schema_enforcement_failed" to AiFailureKind.BAD_SHAPE,
        )
        for ((stop, kind) in expected) {
            reply = 200 to ok(stop = stop)
            val failure = failure(ask())
            assertEquals(kind, failure.kind, stop)
            assertEquals(AiTokens(10, 7), failure.tokens)
        }
        reply = 200 to "{}"
        assertEquals(AiFailureKind.BAD_SHAPE, failure(ask()).kind)
        reply = 200 to ok(text = "sorry")
        assertEquals(AiFailureKind.BAD_SHAPE, failure(ask()).kind)
    }

    @Test
    fun `status, slow and oversized answers become named failures after one request`() {
        reply = 529 to """{"type":"error","error":{"message":"PROVIDER-SECRET"}}"""
        val status = failure(ask())
        assertEquals(AiFailureKind.HTTP_STATUS to 529, status.kind to status.status)
        assertTrue(status.retryable)
        reply = 200 to ok(text = "x".repeat(5_000))
        assertEquals(AiFailureKind.TOO_LARGE, failure(ask("skeleton.ai-anthropic.max-response-size=1KB")).kind)
        delayMs = 2_000
        assertEquals(AiFailureKind.TIMEOUT, failure(ask("skeleton.ai-anthropic.timeout=300ms")).kind)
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
        runner("skeleton.ai-anthropic.api-key=KEY-SECRET").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai-anthropic.model").hasMessageNotContaining("KEY-SECRET")
        }
    }

    @Test
    fun `a request may bring its own time limit`() {
        delayMs = 1_000
        val quick = AiRequest("translate", "s", listOf(AiPart.Text("t")), mapOf("type" to "object"), 10, timeout = Duration.ofMillis(300))
        runner("skeleton.ai-anthropic.api-key=KEY-SECRET", "skeleton.ai-anthropic.model=claude-x")
            .run { assertEquals(AiFailureKind.TIMEOUT, failure(it.getBean(AiClient::class.java).answer(quick)).kind) }
    }

    @Test
    fun `a key with a plain http address stops the start - the key would travel unencrypted`() {
        val plain = "skeleton.ai-anthropic.base-url=http://ai.example.com"
        runner("skeleton.ai-anthropic.api-key=KEY-SECRET", "skeleton.ai-anthropic.model=claude-x", plain).run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai-anthropic.base-url").hasMessageNotContaining("KEY-SECRET")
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
            reply = 400 to """{"type":"error","error":{"message":"PROVIDER-SECRET"}}"""
            ask()
        } finally {
            root.level = before
            root.detachAppender(appender)
        }
        val lines = appender.list.toList().map { "${it.loggerName} ${it.formattedMessage} ${it.throwableProxy?.message.orEmpty()}" } +
            AnthropicAiProperties(apiKey = "KEY-SECRET").toString()
        assertTrue(lines.size > 2)
        assertEquals(emptyList(), lines.filter { "-SECRET" in it })
    }
}
