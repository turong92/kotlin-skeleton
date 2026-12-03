package dev.sumin.skeleton.common.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper

class ProjectFilterTest {
    private val registry = ProjectRegistry.from(
        MockEnvironment()
            .withProperty("skeleton.projects.a.hosts", "a.localhost").withProperty("skeleton.projects.a.schema", "pa")
            .withProperty("skeleton.projects.b.hosts", "b.localhost").withProperty("skeleton.projects.b.schema", "pb")
            .withProperty("skeleton.projects.old.hosts", "old.localhost").withProperty("skeleton.projects.old.status", "closed"),
    )
    private val filter = ProjectFilter(registry, ObjectMapper())

    private fun call(host: String, uri: String = "/api/v1/x"): Pair<MockHttpServletResponse, String?> {
        var seen: String? = "unset"
        val req = MockHttpServletRequest("GET", uri).apply { serverName = host }
        val res = MockHttpServletResponse()
        filter.doFilter(req, res) { _, _ -> seen = ProjectContext.currentOrNull()?.id }
        return res to seen
    }

    @Test
    fun `the project is the one whose host the request came to - and only for that request`() {
        assertEquals("a", call("a.localhost").second)
        assertEquals("b", call("B.localhost").second)
        assertNull(ProjectContext.currentOrNull())
    }

    @Test
    fun `an unknown host is refused with 421 and never reaches the app`() {
        val (res, seen) = call("evil.example")
        assertEquals(421, res.status)
        assertEquals("unset", seen)
        assertTrue(res.contentAsString.contains("COMMON.UNKNOWN_HOST"), res.contentAsString)
    }

    @Test
    fun `the health probe passes without a project - the container asks by localhost`() {
        val (res, seen) = call("localhost", "/health")
        assertEquals(200, res.status)
        assertNull(seen)
    }

    @RestController
    class Echo { @GetMapping("/api/v1/x") fun x() = "project=${ProjectContext.current().id}" }

    private val pathRegistry = ProjectRegistry.from(
        MockEnvironment()
            .withProperty("skeleton.project-routing.mode", "path")
            .withProperty("skeleton.projects.a.schema", "pa")
            .withProperty("skeleton.projects.b.schema", "pb")
            .withProperty("skeleton.projects.old.status", "closed"),
    )
    private val pathMvc = MockMvcBuilders.standaloneSetup(Echo()).addFilters<StandaloneMockMvcBuilder>(ProjectFilter(pathRegistry, ObjectMapper())).build()

    @Test
    fun `path mode - the id after apps picks the project, the prefix is stripped, and the app sees the plain path`() {
        val res = pathMvc.get("/apps/a/api/v1/x").andReturn().response
        assertEquals(200, res.status)
        assertEquals("project=a", res.contentAsString)
        assertEquals("project=b", pathMvc.get("/apps/b/api/v1/x").andReturn().response.contentAsString)
        // 인코딩으로 접두사 규칙을 우회할 수 없다
        assertEquals("project=a", pathMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(java.net.URI.create("/%61pps/a/api/v1/x"))).andReturn().response.contentAsString)
    }

    @Test
    fun `path mode - the filter hands the app the path without the prefix`() {
        var uri: String? = null; var servlet: String? = null
        val req = MockHttpServletRequest("GET", "/apps/a/api/v1/x").apply { servletPath = "/apps/a/api/v1/x" }
        ProjectFilter(pathRegistry, ObjectMapper()).doFilter(req, MockHttpServletResponse()) { r, _ -> r as jakarta.servlet.http.HttpServletRequest; uri = r.requestURI; servlet = r.servletPath }
        assertEquals("/api/v1/x", uri)
        assertEquals("/api/v1/x", servlet)
    }

    @Test
    fun `path mode - an unknown id and a path outside apps are 404 and never reach the app, a closed project is 503, health passes`() {
        listOf("/apps/zzz/api/v1/x", "/api/v1/x", "/apps").forEach { path ->
            val res = pathMvc.get(path).andReturn().response
            assertEquals(404, res.status, path)
            assertTrue(res.contentAsString.contains("COMMON.UNKNOWN_PROJECT"), res.contentAsString)
        }
        assertEquals(503, pathMvc.get("/apps/old/api/v1/x").andReturn().response.status)
        var seen: String? = "unset"
        val res = MockHttpServletResponse()
        ProjectFilter(pathRegistry, ObjectMapper()).doFilter(MockHttpServletRequest("GET", "/health"), res) { _, _ -> seen = ProjectContext.currentOrNull()?.id }
        assertEquals(200, res.status)
        assertNull(seen)
    }

    @Test
    fun `path mode - a path that is not in canonical form is 400 and never reaches the app, so the stripped prefix cannot skew URI and servlet path`() {
        listOf(
            "//apps/a/api/v1/x", "/apps//a/api/v1/x", "/apps/a//api/v1/x", "/apps/a/./api/v1/x", "/apps/a/../b/api/v1/x",
            "/apps/a/%2e%2e/api/v1/x", "/apps;x=1/a/api/v1/x", "/apps/a;x=1/api/v1/x",
        ).forEach { path ->
            var reached = false
            val res = MockHttpServletResponse()
            val req = MockHttpServletRequest("GET", path).apply { servletPath = path }
            ProjectFilter(pathRegistry, ObjectMapper()).doFilter(req, res) { _, _ -> reached = true }
            assertEquals(400, res.status, path)
            assertEquals(false, reached, path)
            assertTrue(res.contentAsString.contains("COMMON.INVALID_PATH"), res.contentAsString)
        }
    }

    @Test
    fun `path mode - an async redispatch sees the already stripped URI and still gets the project and the same plain path`() {
        val filter = ProjectFilter(pathRegistry, ObjectMapper())
        val req = MockHttpServletRequest("GET", "/apps/a/api/v1/x").apply { servletPath = "/apps/a/api/v1/x" }
        filter.doFilter(req, MockHttpServletResponse()) { _, _ -> }
        // 컨테이너가 비동기 재디스패치를 할 때: 같은 요청 객체, 래퍼가 보여 주던 접두사 없는 URI
        req.requestURI = "/api/v1/x"; req.servletPath = "/api/v1/x"; req.dispatcherType = jakarta.servlet.DispatcherType.ASYNC
        var project: String? = null; var uri: String? = null
        val res = MockHttpServletResponse()
        filter.doFilter(req, res) { r, _ -> project = ProjectContext.currentOrNull()?.id; uri = (r as jakarta.servlet.http.HttpServletRequest).requestURI }
        assertEquals(200, res.status)
        assertEquals("a", project)
        assertEquals("/api/v1/x", uri)
    }

    @Test
    fun `a closed project answers 503 service closed - not the 421 of an unknown host - and the app never runs for it`() {
        val (res, seen) = call("old.localhost")
        assertEquals(503, res.status)
        assertEquals("unset", seen)
        assertTrue(res.contentAsString.contains("COMMON.PROJECT_CLOSED"), res.contentAsString)
        assertEquals(listOf("a", "b"), registry.active.map { it.id }, "a closed project is not counted, gets no pool and is not migrated")
    }
}
