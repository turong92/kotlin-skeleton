package dev.sumin.skeleton.adminrelay

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.common.authz.OperatorResult
import dev.sumin.skeleton.common.project.ProjectConfigKeys
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.util.unit.DataSize

class AdminServiceRelayTest {
    private class Seen(val method: String, val uri: String, val body: String, val headers: Map<String, String>)

    private val seen = CopyOnWriteArrayList<Seen>()
    private val actions = CopyOnWriteArrayList<OperatorAction>()
    private var answer: (HttpExchange) -> Unit = { reply(it, 200, """{"ok":true}""") }
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { server ->
        server.executor = executor
        server.createContext("/") { ex ->
            seen += Seen(ex.requestMethod, ex.requestURI.toString(), ex.requestBody.readBytes().decodeToString(), ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() })
            answer(ex)
        }
        server.start()
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun reply(ex: HttpExchange, status: Int, body: String, location: String? = null) {
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.responseHeaders.add("Set-Cookie", "upstream=1")
        location?.let { ex.responseHeaders.add("Location", it) }
        ex.sendResponseHeaders(status, body.toByteArray().size.toLong())
        ex.responseBody.use { it.write(body.toByteArray()) }
    }

    /** reader 는 읽기만, writer 는 둘 다. 역할 ADMIN 은 전권 */
    private val access = object : OperatorAccess {
        override fun permissionsOf(ref: OperatorRef): Set<String> = when {
            "ADMIN" in ref.tokenRoles -> setOf("*")
            ref.accountId == "reader" -> setOf("x.read")
            ref.accountId == "writer" -> setOf("x.read", "x.write")
            else -> emptySet()
        }
    }

    private val route = RelayRoute(
        "/api/v1/ops", "/api/v1/admin",
        listOf(RelayRule("GET", "/items/{id}", "x.read"), RelayRule("POST", "/items/{id}", "x.write")),
    )

    private fun properties(change: AdminServiceRelayProperties.() -> Unit = {}) = AdminServiceRelayProperties().apply {
        baseUrl = "http://127.0.0.1:${server.address.port}"
        serviceToken = "tok"
        change()
    }

    private fun relay(props: AdminServiceRelayProperties = properties()) = AdminServiceRelay({ props }, access, { actions += it })

    private fun request(method: String, uri: String, body: String? = null) = MockHttpServletRequest(method, uri).apply {
        if (body != null) {
            contentType = "application/json"
            setContent(body.toByteArray())
        }
    }

    private fun who(name: String, vararg authorities: String) = TestingAuthenticationToken(name, "n/a", *authorities)

    private fun status(block: () -> Unit) = assertFailsWith<ApplicationException> { block() }.status.value()

    @Test
    fun `허용된 요청은 method · 쿼리 · 본문 · 상태를 그대로 넘기고 서비스 자격 헤더만 더한다`() {
        answer = { reply(it, 409, """{"code":"X"}""") }
        val request = request("POST", "/api/v1/ops/items/a1", """{"n":1}""").apply {
            queryString = "q=1&r=%20"
            addHeader("Authorization", "Bearer user-jwt")
            addHeader("Cookie", "session=1")
            addHeader("X-Admin-Service-Token", "forged")
            addHeader("X-Admin-Operator", "someone-else")
        }

        val response = relay(properties { serviceToken = " tok\n" }).handle(who("writer"), request, route)

        assertEquals(409, response.statusCode.value())
        assertContentEquals("""{"code":"X"}""".toByteArray(), response.body)
        assertEquals("no-store", response.headers.cacheControl)
        assertEquals("application/json", response.headers.contentType.toString())
        assertNull(response.headers.getFirst("Set-Cookie"))
        val sent = seen.single()
        assertEquals("POST /api/v1/admin/items/a1?q=1&r=%20", "${sent.method} ${sent.uri}")
        assertEquals("""{"n":1}""", sent.body)
        assertEquals("tok", sent.headers["x-admin-service-token"])
        assertEquals("writer", sent.headers["x-admin-operator"])
        assertNull(sent.headers["authorization"])
        assertNull(sent.headers["cookie"])
    }

    @Test
    fun `컨텍스트 경로는 떼고 본다`() {
        val request = request("GET", "/base/api/v1/ops/items/a1").apply { contextPath = "/base" }
        assertEquals(200, relay().handle(who("reader"), request, route).statusCode.value())
        assertEquals("/api/v1/admin/items/a1", seen.single().uri)
    }

    @Test
    fun `권한 — 익명 401, 모자라면 403, 토큰 역할은 판정에 들어간다`() {
        assertEquals(401, status { relay().handle(null, request("GET", "/api/v1/ops/items/a1"), route) })
        assertEquals(403, status { relay().handle(who("reader"), request("POST", "/api/v1/ops/items/a1", "{}"), route) })
        assertTrue(seen.isEmpty())
        assertEquals(200, relay().handle(who("boss", "ROLE_ADMIN"), request("POST", "/api/v1/ops/items/a1", "{}"), route).statusCode.value())
    }

    @Test
    fun `익명 · 미인증 Authentication 은 401 이고 앱에 닿지 않는다`() {
        val anonymous = AnonymousAuthenticationToken("key", "anonymousUser", listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
        val unverified = who("boss", "ROLE_ADMIN").apply { isAuthenticated = false }
        listOf(anonymous, unverified).forEach { auth ->
            assertEquals(401, status { relay().handle(auth, request("POST", "/api/v1/ops/items/a1", "{}"), route) })
            assertEquals(401, status { relay().handle(auth, request("GET", "/api/v1/ops/secret"), route) })
        }
        assertTrue(seen.isEmpty())
        assertTrue(actions.isEmpty())
    }

    @Test
    fun `열 경로가 없으면 무엇이 빠졌는지 말한다`() {
        val noRoutes = assertFailsWith<IllegalArgumentException> { relay().handle(who("reader"), request("GET", "/api/v1/ops/items/a1")) }
        assertTrue("RelayRoute" in noRoutes.message.orEmpty(), noRoutes.message)
        val noRules = assertFailsWith<IllegalArgumentException> { RelayRoute("/api/v1/ops", "/api/v1/admin", emptyList()) }
        assertTrue("RelayRule" in noRules.message.orEmpty(), noRules.message)
    }

    @Test
    fun `꺼져 있으면 본문 크기를 보기 전에 404`() {
        val off = properties { serviceToken = ""; maxRequestBytes = DataSize.ofBytes(4) }
        assertEquals(404, status { relay(off).handle(who("writer"), request("POST", "/api/v1/ops/items/a1", "12345"), route) })
    }

    @Test
    fun `목록 밖 경로는 권한이 하나도 없으면 403, 있으면 404 — 열린 경로가 새지 않는다`() {
        assertEquals(403, status { relay().handle(who("nobody"), request("GET", "/api/v1/ops/secret"), route) })
        assertEquals(404, status { relay().handle(who("reader"), request("GET", "/api/v1/ops/secret"), route) })
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `쓰기만 기록하고 본문은 남기지 않는다 — 거절도 남는다`() {
        relay().handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route)
        assertTrue(actions.isEmpty())

        relay().handle(who("writer"), request("POST", "/api/v1/ops/items/a1", """{"secret":"s"}"""), route)
        status { relay().handle(who("reader"), request("POST", "/api/v1/ops/items/a1", "{}"), route) }

        assertEquals(listOf(OperatorResult.SUCCESS, OperatorResult.DENIED), actions.map { it.result })
        assertEquals("admin-relay.relayed", actions.first().action)
        assertEquals("writer", actions.first().actorId)
        assertEquals("/api/v1/ops/items/a1", actions.first().targetId)
        assertEquals(mapOf("method" to "POST", "status" to "200"), actions.first().detail)
        assertEquals("403", actions.last().detail["status"])
    }

    @Test
    fun `설정이 비면 꺼져 404 — 기본값`() {
        listOf(AdminServiceRelayProperties(), properties { serviceToken = " " }, properties { baseUrl = "" }).forEach { off ->
            assertEquals(404, status { relay(off).handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) })
        }
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `https 가 아닌 밖 주소로는 토큰을 보내지 않는다`() {
        listOf("http://api.example.com", "ftp://localhost").forEach { url ->
            assertEquals(502, status { relay(properties { baseUrl = url }).handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) }, url)
        }
    }

    @Test
    fun `앱이 서비스 자격을 거절한 401 · 403 은 502 로 바꾼다`() {
        listOf(401, 403).forEach { upstream ->
            answer = { reply(it, upstream, "{}") }
            val error = assertFailsWith<ApplicationException> { relay().handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) }
            assertEquals(502, error.status.value())
            assertEquals("ADMIN.APP_API_REJECTED", error.errorCode.code)
        }
    }

    @Test
    fun `리다이렉트는 따라가지 않는다 — 토큰이 다른 곳으로 가지 않는다`() {
        answer = { reply(it, 302, "", location = "http://127.0.0.1:${server.address.port}/elsewhere") }
        assertEquals(302, relay().handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route).statusCode.value())
        assertEquals(1, seen.size)
    }

    @Test
    fun `요청 본문 상한을 넘으면 413 이고 앱에 닿지 않는다`() {
        val small = properties { maxRequestBytes = DataSize.ofBytes(4) }
        assertEquals(413, status { relay(small).handle(who("writer"), request("POST", "/api/v1/ops/items/a1", "12345"), route) })
        assertTrue(seen.isEmpty())
        assertEquals(200, relay(small).handle(who("writer"), request("POST", "/api/v1/ops/items/a1", "1234"), route).statusCode.value())
    }

    @Test
    fun `응답 상한을 넘으면 502, 시간 상한을 넘으면 504`() {
        answer = { reply(it, 200, "x".repeat(100)) }
        val small = properties { maxResponseBytes = DataSize.ofBytes(10) }
        assertEquals(502, status { relay(small).handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) })

        answer = { Thread.sleep(2_000); reply(it, 200, "{}") }
        val quick = properties { timeout = Duration.ofMillis(200) }
        assertEquals(504, status { relay(quick).handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) })
    }

    @Test
    fun `프로젝트가 있으면 그 프로젝트가 직접 적은 값만 — 공통 값으로 내려가지 않는다`() {
        val env = MockEnvironment()
            .withProperty("skeleton.project-routing.mode", "path")
            .withProperty("skeleton.projects.one.schema", "public")
            .withProperty("skeleton.projects.one.config.adminservicerelay.baseurl", "http://127.0.0.1:${server.address.port}")
            .withProperty("skeleton.projects.one.config.adminservicerelay.servicetoken", "one-token")
            .withProperty("skeleton.projects.two.schema", "two")
        val registry = ProjectRegistry.from(env, ProjectConfigKeys.SUPPORTED)
        val relay = AdminServiceRelay(projectProperties(registry), access, { actions += it })

        ProjectContext.runIn(registry.byId("one")!!) { relay.handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) }
        assertEquals("one-token", seen.single().headers["x-admin-service-token"])
        ProjectContext.runIn(registry.byId("two")!!) {
            assertEquals(404, status { relay.handle(who("reader"), request("GET", "/api/v1/ops/items/a1"), route) })
        }
    }
}
