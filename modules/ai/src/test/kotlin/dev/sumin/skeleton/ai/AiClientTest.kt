package dev.sumin.skeleton.ai

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.assertj.core.api.Assertions.assertThat
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import tools.jackson.module.kotlin.jacksonObjectMapper

class AiClientTest {
    private val runner = ApplicationContextRunner().withConfiguration(AutoConfigurations.of(AiAutoConfiguration::class.java))

    private val request = AiRequest(
        purpose = "inquiry-reply",
        system = "지시문-비밀",
        parts = listOf(AiPart.Text("손님-글"), AiPart.Image("image/png", byteArrayOf(1, 2, 3))),
        schema = mapOf("type" to "object"),
        maxOutputTokens = 100,
    )

    private class FakeProvider(
        override val id: String,
        override val configured: Boolean = true,
        private val result: () -> AiResult,
    ) : AiProvider {
        override val model = "$id-set"
        var calls = 0
        override fun answer(request: AiRequest): AiResult {
            calls++
            return result()
        }
    }

    private fun success(model: String) =
        AiResult.Success(jacksonObjectMapper().createObjectNode().put("a", "답-비밀"), model, AiTokens(11, 7))

    private fun ApplicationContextRunner.with(vararg providers: FakeProvider) =
        providers.fold(this) { r, p -> r.withBean(p.id, AiProvider::class.java, { p }) }

    private fun assertDisabled(result: AiResult) {
        val failure = assertIs<AiResult.Failure>(result)
        assertEquals(AiFailureKind.DISABLED, failure.kind)
        assertFalse(failure.retryable)
    }

    @Test
    fun `without an adapter the app starts and every call answers disabled`() {
        runner.run { context ->
            assertThat(context).hasNotFailed()
            val client = context.getBean(AiClient::class.java)
            assertFalse(client.available(request.purpose))
            assertDisabled(client.answer(request))
        }
    }

    @Test
    fun `the only adapter is used without choosing it`() {
        val gemini = FakeProvider("gemini") { success("g-1") }
        runner.with(gemini).run { context ->
            val client = context.getBean(AiClient::class.java)
            assertTrue(client.available(request.purpose))
            assertEquals("g-1", assertIs<AiResult.Success>(client.answer(request)).model)
        }
    }

    @Test
    fun `with two adapters the setting chooses - the other one is never called`() {
        val gemini = FakeProvider("gemini") { success("g-1") }
        val anthropic = FakeProvider("anthropic") { success("c-1") }
        runner.with(gemini, anthropic).withPropertyValues("skeleton.ai.provider=anthropic").run { context ->
            assertEquals("c-1", assertIs<AiResult.Success>(context.getBean(AiClient::class.java).answer(request)).model)
            assertEquals(0, gemini.calls)
        }
    }

    @Test
    fun `with two adapters and no choice nothing is sent anywhere`() {
        val gemini = FakeProvider("gemini") { success("g-1") }
        val anthropic = FakeProvider("anthropic") { success("c-1") }
        runner.with(gemini, anthropic).run { context ->
            assertThat(context).hasNotFailed()
            assertDisabled(context.getBean(AiClient::class.java).answer(request))
            assertEquals(0, gemini.calls + anthropic.calls)
        }
    }

    @Test
    fun `the chosen adapter without a key is disabled - it does not fall over to the other company`() {
        val gemini = FakeProvider("gemini", configured = false) { success("g-1") }
        val anthropic = FakeProvider("anthropic") { success("c-1") }
        runner.with(gemini, anthropic).withPropertyValues("skeleton.ai.provider=gemini").run { context ->
            assertDisabled(context.getBean(AiClient::class.java).answer(request))
            assertEquals(0, gemini.calls + anthropic.calls)
        }
    }

    @Test
    fun `choosing an adapter that is not there stops the start and names what is there`() {
        runner.with(FakeProvider("gemini") { success("g-1") }).withPropertyValues("skeleton.ai.provider=gemni").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai.provider").hasMessageContaining("gemini")
        }
    }

    private fun purposed(purpose: String) = AiRequest(purpose, request.system, request.parts, request.schema, request.maxOutputTokens)

    @Test
    fun `a purpose goes to its own provider and the rest to the default one`() {
        val gemini = FakeProvider("gemini") { success("g-1") }
        val anthropic = FakeProvider("anthropic") { success("c-1") }
        runner.with(gemini, anthropic)
            .withPropertyValues("skeleton.ai.provider=anthropic", "skeleton.ai.purposes.gemini=inquiry-reply, effect_suggest.v2")
            .run { context ->
                val client = context.getBean(AiClient::class.java)
                fun model(purpose: String) = assertIs<AiResult.Success>(client.answer(purposed(purpose))).model
                assertEquals(listOf("g-1", "g-1", "c-1"), listOf("inquiry-reply", "effect_suggest.v2", "translate").map(::model))
            }
    }

    @Test
    fun `a purpose whose provider has no key is off - the default company does not get its words`() {
        val gemini = FakeProvider("gemini", configured = false) { success("g-1") }
        val anthropic = FakeProvider("anthropic") { success("c-1") }
        runner.with(gemini, anthropic)
            .withPropertyValues("skeleton.ai.provider=anthropic", "skeleton.ai.purposes.gemini=inquiry-reply")
            .run { context ->
                val client = context.getBean(AiClient::class.java)
                assertDisabled(client.answer(request))
                assertEquals(0, gemini.calls + anthropic.calls)
                assertEquals(listOf(false, true), listOf("inquiry-reply", "translate").map(client::available))
            }
    }

    @Test
    fun `a wrong purpose setting stops the start`() {
        val wrong = mapOf(
            "skeleton.ai.purposes.gemni=inquiry-reply" to "gemni",
            "skeleton.ai.purposes.gemini=Inquiry-Reply" to "Inquiry-Reply",
        )
        for ((property, named) in wrong) {
            runner.with(FakeProvider("gemini") { success("g-1") }).withPropertyValues(property).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai.purposes").hasMessageContaining(named)
            }
        }
        runner.with(FakeProvider("gemini") { success("g-1") }, FakeProvider("anthropic") { success("c-1") })
            .withPropertyValues("skeleton.ai.purposes.gemini=translate", "skeleton.ai.purposes.anthropic=translate")
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("translate")
            }
    }

    @Test
    fun `a gate that refuses or breaks stops the call before any money is spent`() {
        // 상한 저장소가 죽은 것이 «오늘 한도를 다 썼다»로 보이면 안 된다
        val gates = mapOf(
            AiCallGate { _, _, _ -> false } to AiFailureKind.LIMITED,
            AiCallGate { _, _, _ -> error("표-속사정") } to AiFailureKind.INTERNAL,
        )
        for ((gate, kind) in gates) {
            val gemini = FakeProvider("gemini") { success("g-1") }
            var heard = 0
            val logs = capturingLogs {
                runner.with(gemini)
                    .withBean(AiCallGate::class.java, { gate })
                    .withBean(AiUsageListener::class.java, { AiUsageListener { heard++ } })
                    .run { context ->
                        val failure = assertIs<AiResult.Failure>(context.getBean(AiClient::class.java).answer(request))
                        assertEquals(kind, failure.kind)
                        assertFalse(failure.retryable)
                    }
            }
            assertEquals(0, gemini.calls + heard)
            assertTrue(logs.none { it.contains("표-속사정") }, logs.toString())
        }
    }

    @Test
    fun `the gate is asked once with the chosen provider and never for a disabled call`() {
        val asked = mutableListOf<String>()
        val gate = AiCallGate { request, provider, model -> asked.add("${request.purpose} $provider $model ${request.maxOutputTokens}") }
        runner.with(FakeProvider("gemini") { success("g-1") }).withBean(AiCallGate::class.java, { gate })
            .run { assertIs<AiResult.Success>(it.getBean(AiClient::class.java).answer(request)) }
        runner.withBean(AiCallGate::class.java, { gate }).run { assertDisabled(it.getBean(AiClient::class.java).answer(request)) }
        assertEquals(listOf("inquiry-reply gemini gemini-set 100"), asked)
    }

    @Test
    fun `a call that got no answer still names the model and says whether it reached the provider`() {
        val calls = mutableListOf<AiCall>()
        val results = ArrayDeque(listOf(AiResult.Failure(AiFailureKind.TIMEOUT), AiResult.Failure(AiFailureKind.NETWORK, connected = false)))
        runner.with(FakeProvider("gemini") { results.removeFirst() })
            .withBean(AiUsageListener::class.java, { AiUsageListener { calls += it } })
            .run { context -> repeat(2) { context.getBean(AiClient::class.java).answer(request) } }
        assertEquals(listOf("gemini-set" to true, "gemini-set" to false), calls.map { it.model to it.connected })
    }

    @Test
    fun `a purpose missing from the list is named once when it goes to the chosen default`() {
        fun named(vararg properties: String) = capturingLogs {
            runner.with(FakeProvider("gemini") { success("g-1") }, FakeProvider("anthropic") { success("c-1") })
                .withPropertyValues("skeleton.ai.purposes.gemini=inquiry-reply", *properties)
                .run { context ->
                    val client = context.getBean(AiClient::class.java)
                    for (purpose in listOf("inquiry-reply", "translate", "translate", "summary")) client.answer(purposed(purpose))
                }
        }.filter { "skeleton.ai.purposes" in it && "anthropic" in it && "several" !in it }

        val logs = named("skeleton.ai.provider=anthropic")
        assertEquals(listOf(true, true), listOf("translate", "summary").map { purpose -> logs.count { purpose in it } == 1 }, logs.toString())
        assertEquals(2, logs.size, logs.toString())
        assertEquals(emptyList(), named(), "기본 공급자를 비우면 보내지 않으니 알릴 것도 없다")
    }

    @Test
    fun `the provider decides over the status when it says whether to retry`() {
        fun http(status: Int, shouldRetry: Boolean?) = AiResult.Failure(AiFailureKind.HTTP_STATUS, status = status, shouldRetry = shouldRetry).retryable
        assertEquals(listOf(false, true, true), listOf(http(500, false), http(500, null), http(400, true)))
    }

    @Test
    fun `the hook hears successes and failures with tokens but not disabled calls`() {
        val calls = mutableListOf<AiCall>()
        val failure = AiResult.Failure(AiFailureKind.TRUNCATED, model = "g-1", tokens = AiTokens(5, 100))
        val results = ArrayDeque(listOf(success("g-1"), failure))
        val listener = AiUsageListener { calls += it }
        runner.with(FakeProvider("gemini") { results.removeFirst() }).withBean(AiUsageListener::class.java, { listener }).run { context ->
            val client = context.getBean(AiClient::class.java)
            client.answer(request)
            client.answer(request)
        }
        assertEquals(listOf("inquiry-reply", "inquiry-reply"), calls.map { it.purpose })
        assertEquals(listOf("gemini", "gemini"), calls.map { it.provider })
        assertEquals(listOf(null, AiFailureKind.TRUNCATED), calls.map { it.failure })
        assertEquals(listOf(AiTokens(11, 7), AiTokens(5, 100)), calls.map { it.tokens })
        assertEquals(listOf(100, 100), calls.map { it.maxOutputTokens }, "토큰을 모르는 실패를 셀 때 쓴다")

        calls.clear()
        runner.withBean(AiUsageListener::class.java, { listener }).run { it.getBean(AiClient::class.java).answer(request) }
        assertEquals(emptyList(), calls)
    }

    @Test
    fun `a throwing hook does not lose the answer and the next hook still hears it`() {
        var heard = 0
        val logs = capturingLogs {
            runner.with(FakeProvider("gemini") { success("g-1") })
                .withBean("bad", AiUsageListener::class.java, { AiUsageListener { error("훅-속사정") } })
                .withBean("good", AiUsageListener::class.java, { AiUsageListener { heard++ } })
                .run { context -> assertIs<AiResult.Success>(context.getBean(AiClient::class.java).answer(request)) }
        }
        assertEquals(1, heard)
        assertTrue(logs.any { it.contains("IllegalStateException") }, logs.toString())
        assertTrue(logs.none { it.contains("훅-속사정") }, logs.toString())
    }

    @Test
    fun `an adapter that throws becomes a named failure and its message is not logged`() {
        val logs = capturingLogs {
            runner.with(FakeProvider("gemini") { error("손님-글 을 처리하다 깨짐") }).run { context ->
                val failure = assertIs<AiResult.Failure>(context.getBean(AiClient::class.java).answer(request))
                assertEquals(AiFailureKind.INTERNAL, failure.kind)
            }
        }
        assertTrue(logs.none { it.contains("손님-글") }, logs.toString())
    }

    @Test
    fun `printing a request or an answer shows sizes - not the words`() {
        val printed = "$request ${request.parts} ${success("g-1")}"
        for (secret in listOf("지시문-비밀", "손님-글", "답-비밀")) assertFalse(printed.contains(secret), printed)
        assertTrue(printed.contains("inquiry-reply"), printed)
    }

    @Test
    fun `only failures that may pass next time are retryable`() {
        fun http(status: Int) = AiResult.Failure(AiFailureKind.HTTP_STATUS, status = status).retryable
        assertEquals(listOf(true, true, true, true), listOf(408, 429, 500, 529).map(::http))
        assertEquals(listOf(false, false, false, false), listOf(400, 401, 403, 404).map(::http))
        val retryable = AiFailureKind.entries.filter { AiResult.Failure(it).retryable }
        assertEquals(listOf(AiFailureKind.TIMEOUT, AiFailureKind.NETWORK, AiFailureKind.BAD_SHAPE), retryable)
        assertNull(AiResult.Failure(AiFailureKind.TIMEOUT).status)
    }

    private fun capturingLogs(block: () -> Unit): List<String> {
        val root = LoggerFactory.getLogger("dev.sumin.skeleton.ai") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(appender)
        try {
            block()
        } finally {
            root.detachAppender(appender)
        }
        return appender.list.map { "${it.formattedMessage} ${it.throwableProxy?.message.orEmpty()}" }
    }
}
