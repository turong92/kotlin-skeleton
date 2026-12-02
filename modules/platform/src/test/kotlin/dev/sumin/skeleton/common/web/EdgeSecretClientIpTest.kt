package dev.sumin.skeleton.common.web

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.ObjectMapper

/**
 * `client-ip.mode=edge-secret`: only a caller that proves the origin secret (`X-Origin-Auth`, compared by SHA-256) may name the client with
 * Cloudflare's headers. Nothing else - no peer address, no trusted-proxies list - is believed.
 */
class EdgeSecretClientIpTest {
    private val secretA = "acme-origin-secret-A-0123456789"
    private val secretB = "acme-origin-secret-B-9876543210"

    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun ips(vararg hashes: String) = ClientIps(WebProperties.ClientIp(mode = ClientIpMode.EDGE_SECRET, edgeSecretSha256 = hashes.toList()))

    private fun filter(ips: ClientIps, exempt: Set<String> = emptySet()) = ClientIpFilter(ips, ObjectMapper(), EdgeSecretExemptPaths { exempt })

    private class Outcome(val status: Int, val passed: Boolean, val client: ClientAddress?, val body: String)

    private fun run(filter: ClientIpFilter, ips: ClientIps, path: String = "/api/v1/x", method: String = "GET", build: MockHttpServletRequest.() -> Unit): Outcome {
        val request = MockHttpServletRequest(method, path).apply { remoteAddr = "203.0.113.9"; build() }
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)
        val passed = chain.request != null
        return Outcome(response.status, passed, if (passed) ips.of(request) else null, response.contentAsString)
    }

    @Test
    fun `forwards CF client ip only with valid origin secret`() {
        val ips = ips(sha256(secretA))
        val out = run(filter(ips), ips) {
            addHeader("X-Origin-Auth", secretA)
            addHeader("CF-Connecting-IP", "198.51.100.20")
            addHeader("CF-IPCountry", "kr")
        }
        assertTrue(out.passed)
        assertEquals("198.51.100.20", out.client?.ip)
        assertEquals("KR", out.client?.country)
    }

    @Test
    fun `rejects missing or wrong origin secret with 403`() {
        val ips = ips(sha256(secretA))
        val missing = run(filter(ips), ips) { addHeader("CF-Connecting-IP", "198.51.100.20") }
        val wrong = run(filter(ips), ips) { addHeader("X-Origin-Auth", secretB); addHeader("CF-Connecting-IP", "198.51.100.20") }
        listOf(missing, wrong).forEach {
            assertEquals(403, it.status)
            assertEquals(false, it.passed)
            assertTrue(it.body.contains("COMMON.FORBIDDEN"), it.body)
        }
    }

    @Test
    fun `rejects malformed origin header with 403`() {
        val ips = ips(sha256(secretA))
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(appender)
        try {
            val long = "z".repeat(8193)
            val cases = listOf<Pair<String, MockHttpServletRequest.() -> Unit>>(
                "empty" to { addHeader("X-Origin-Auth", "") },
                "blank" to { addHeader("X-Origin-Auth", "   ") },
                "too long" to { addHeader("X-Origin-Auth", long) },
                "two headers" to { addHeader("X-Origin-Auth", secretA); addHeader("X-Origin-Auth", secretA) },
            )
            cases.forEach { (name, build) ->
                val out = run(filter(ips), ips, build = build)
                assertEquals(403, out.status, name)
                assertEquals(false, out.passed, name)
            }
            val logged = appender.list.joinToString("\n") { it.formattedMessage + " " + (it.throwableProxy?.message ?: "") }
            assertTrue(!logged.contains(secretA) && !logged.contains(long) && !logged.contains(sha256(secretA)), logged)
        } finally {
            root.detachAppender(appender)
        }
    }

    @Test
    fun `accepts either of two hashes`() {
        val ips = ips(sha256(secretA), sha256(secretB))
        listOf(secretA, secretB).forEach { secret ->
            val out = run(filter(ips), ips) { addHeader("X-Origin-Auth", secret); addHeader("CF-Connecting-IP", "198.51.100.20") }
            assertTrue(out.passed, secret)
            assertEquals("198.51.100.20", out.client?.ip)
        }
    }

    @Test
    fun `exempt path passes without secret and does not trust CF headers`() {
        val ips = ips(sha256(secretA))
        val drain = "/internal/jobs/drain"
        val out = run(filter(ips, setOf(drain)), ips, path = drain, method = "POST") {
            addHeader("CF-Connecting-IP", "198.51.100.20")
            addHeader("CF-IPCountry", "KR")
        }
        assertTrue(out.passed)
        assertEquals("203.0.113.9", out.client?.ip)
        assertNull(out.client?.country)
        // 정확히 일치하는 POST 경로만 면제한다
        assertEquals(403, run(filter(ips, setOf(drain)), ips, path = drain, method = "GET") {}.status)
        assertEquals(403, run(filter(ips, setOf(drain)), ips, path = "$drain/x", method = "POST") {}.status)
    }

    @Test
    fun `GET and HEAD health pass without secret for platform probes`() {
        val ips = ips(sha256(secretA))
        listOf("GET", "HEAD").forEach { m ->
            val out = run(filter(ips), ips, path = "/health", method = m) { addHeader("CF-Connecting-IP", "198.51.100.20") }
            assertTrue(out.passed, m)
            assertEquals("203.0.113.9", out.client?.ip)
        }
        assertEquals(403, run(filter(ips), ips, path = "/health", method = "POST") {}.status)
        assertEquals(403, run(filter(ips), ips, path = "/health/x", method = "GET") {}.status)
    }

    @Test
    fun `edge-secret without hashes fails startup naming skeleton web client-ip edge-secret-sha256`() {
        val runner = WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebPolicyAutoConfiguration::class.java))
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
        val bad = listOf(
            emptyList(),
            listOf("skeleton.web.client-ip.edge-secret-sha256=not-hex"),
            listOf("skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA).uppercase()}"),
            listOf("skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA)},${sha256(secretB)},${sha256("c")}"),
        )
        bad.forEach { extra ->
            runner.withPropertyValues("skeleton.web.client-ip.mode=edge-secret", *extra.toTypedArray()).run { context ->
                val message = generateSequence(context.startupFailure as Throwable?) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
                assertTrue(message.contains("skeleton.web.client-ip.edge-secret-sha256"), message)
                assertTrue(!message.contains("not-hex"), message)
            }
        }
    }

    @Test
    fun `the gate is registered from the long property name alone - no alias, no build-time condition`() {
        WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebPolicyAutoConfiguration::class.java))
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
            .withPropertyValues("skeleton.web.client-ip.mode=edge-secret", "skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA)}")
            .run { context ->
                val filter = context.getBeansOfType(org.springframework.boot.web.servlet.FilterRegistrationBean::class.java).values
                    .map { it.filter }.filterIsInstance<ClientIpFilter>().single()
                val response = MockHttpServletResponse()
                filter.doFilter(MockHttpServletRequest("GET", "/api/v1/x"), response, MockFilterChain())
                assertEquals(403, response.status)
            }
    }

    /** Cloudflare 가 아닌 엣지(직접 운영하는 nginx 등)는 자기 헤더 이름을 쓴다 — CF 이름을 흉내 내지 않아도 된다 */
    private fun customIps(hash: String) = ClientIps(
        WebProperties.ClientIp(
            mode = ClientIpMode.EDGE_SECRET,
            edgeSecretSha256 = listOf(hash),
            originAuthHeader = "X-Edge-Auth",
            clientIpHeader = "X-Client-IP",
            countryHeader = "X-Client-Country",
        ),
    )

    @Test
    fun `custom header names carry the secret, client ip and country`() {
        val ips = customIps(sha256(secretA))
        val out = run(filter(ips), ips) {
            addHeader("X-Edge-Auth", secretA)
            addHeader("X-Client-IP", "198.51.100.20")
            addHeader("X-Client-Country", "us")
        }
        assertTrue(out.passed)
        assertEquals("198.51.100.20", out.client?.ip)
        assertEquals("US", out.client?.country)
        assertEquals("X-Client-Country", ips.countryHeader)
    }

    @Test
    fun `client ip and country headers with more than one value are not believed`() {
        val ips = ips(sha256(secretA))
        val out = run(filter(ips), ips) {
            addHeader("X-Origin-Auth", secretA)
            addHeader("CF-Connecting-IP", "198.51.100.20")
            addHeader("CF-Connecting-IP", "192.0.2.77")
            addHeader("CF-IPCountry", "KR")
            addHeader("CF-IPCountry", "US")
        }
        assertTrue(out.passed)
        assertEquals("203.0.113.9", out.client?.ip)
        assertNull(out.client?.country)
    }

    @Test
    fun `with custom names the Cloudflare names are neither the gate nor believed`() {
        val ips = customIps(sha256(secretA))
        // 비밀을 옛 이름으로 보내면 관문을 못 넘는다
        val oldName = run(filter(ips), ips) { addHeader("X-Origin-Auth", secretA); addHeader("X-Client-IP", "198.51.100.20") }
        assertEquals(403, oldName.status)
        assertEquals(false, oldName.passed)
        // 비밀이 맞아도 CF 이름의 주소 · 나라는 읽지 않는다 - 피어 주소, 나라 없음
        val forged = run(filter(ips), ips) {
            addHeader("X-Edge-Auth", secretA)
            addHeader("CF-Connecting-IP", "198.51.100.20")
            addHeader("CF-IPCountry", "KR")
        }
        assertTrue(forged.passed)
        assertEquals("203.0.113.9", forged.client?.ip)
        assertNull(forged.client?.country)
    }

    @Test
    fun `header names change only edge-secret - cloudflare mode keeps CF-IPCountry`() {
        assertEquals("CF-IPCountry", ips(sha256(secretA)).countryHeader)
        assertEquals("CF-IPCountry", ClientIps().countryHeader)
        val cloudflare = ClientIps(
            WebProperties.ClientIp(mode = ClientIpMode.CLOUDFLARE, trustedProxies = listOf("127.0.0.1/32"), clientIpHeader = "X-Client-IP", countryHeader = "X-Client-Country"),
        )
        assertEquals("CF-IPCountry", cloudflare.countryHeader)
        val request = MockHttpServletRequest().apply {
            remoteAddr = "127.0.0.1"
            addHeader("CF-Connecting-IP", "198.51.100.20")
            addHeader("CF-IPCountry", "KR")
            addHeader("X-Client-IP", "192.0.2.1")
            addHeader("X-Client-Country", "US")
        }
        assertEquals(ClientAddress("198.51.100.20", "198.51.100.20", "KR"), cloudflare.of(request))
    }

    @Test
    fun `blank header names fail startup naming the property`() {
        val runner = WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebPolicyAutoConfiguration::class.java))
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
        listOf("origin-auth-header", "client-ip-header", "country-header").forEach { name ->
            runner.withPropertyValues(
                "skeleton.web.client-ip.mode=edge-secret",
                "skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA)}",
                "skeleton.web.client-ip.$name= ",
            ).run { context ->
                val message = generateSequence(context.startupFailure as Throwable?) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
                assertTrue(message.contains("skeleton.web.client-ip.$name"), message)
            }
        }
    }

    @Test
    fun `header names that are not HTTP tokens or that repeat fail startup naming the property`() {
        val runner = WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebPolicyAutoConfiguration::class.java))
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
        val bad = listOf(
            listOf("origin-auth-header=X Edge Auth") to listOf("origin-auth-header"),
            listOf("client-ip-header=X-Client:IP") to listOf("client-ip-header"),
            listOf("country-header=X-Country(2)") to listOf("country-header"),
            listOf("client-ip-header=X-Origin-Auth") to listOf("origin-auth-header", "client-ip-header"),
            listOf("origin-auth-header=X-Edge", "country-header=x-edge") to listOf("origin-auth-header", "country-header"),
            listOf("client-ip-header=X-Client", "country-header=X-CLIENT") to listOf("client-ip-header", "country-header"),
        )
        bad.forEach { (extra, named) ->
            runner.withPropertyValues(
                "skeleton.web.client-ip.mode=edge-secret",
                "skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA)}",
                *extra.map { "skeleton.web.client-ip.$it" }.toTypedArray(),
            ).run { context ->
                val message = generateSequence(context.startupFailure as Throwable?) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
                named.forEach { assertTrue(message.contains("skeleton.web.client-ip.$it"), "$extra: $message") }
            }
        }
    }

    @Test
    fun `custom header names bind from properties`() {
        WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebPolicyAutoConfiguration::class.java))
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
            .withPropertyValues(
                "skeleton.web.client-ip.mode=edge-secret",
                "skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA)}",
                "skeleton.web.client-ip.origin-auth-header=X-Edge-Auth",
                "skeleton.web.client-ip.client-ip-header=X-Client-IP",
                "skeleton.web.client-ip.country-header=X-Client-Country",
            ).run { context ->
                val ips = context.getBean(ClientIps::class.java)
                val request = MockHttpServletRequest().apply {
                    remoteAddr = "203.0.113.9"
                    addHeader("X-Edge-Auth", secretA)
                    addHeader("X-Client-IP", "198.51.100.20")
                    addHeader("X-Client-Country", "JP")
                }
                assertEquals(ClientAddress("198.51.100.20", "198.51.100.20", "JP"), ips.resolve(request))
            }
    }

    @Test
    fun `edge-secret does not require trusted-proxies`() {
        val runner = WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebPolicyAutoConfiguration::class.java))
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
        runner.withPropertyValues(
            "skeleton.web.client-ip.mode=edge-secret",
            "skeleton.web.client-ip.trusted-proxies=",
            "skeleton.web.client-ip.edge-secret-sha256=${sha256(secretA)}",
        ).run { context ->
            assertNull(context.startupFailure)
            assertTrue(context.getBean(ClientIps::class.java).configured)
        }
    }
}
