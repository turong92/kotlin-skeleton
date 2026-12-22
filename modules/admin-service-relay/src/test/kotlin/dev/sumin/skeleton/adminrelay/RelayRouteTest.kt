package dev.sumin.skeleton.adminrelay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RelayRouteTest {
    private val ruled = RelayRoute(
        "/api/v1/ops", "/api/v1/admin",
        listOf(
            RelayRule("GET", "/pages/{id}/erase", "p.read"),
            RelayRule("POST", "/pages/{id}/erase", "p.danger"),
            RelayRule("PUT", "/catalog/{kind}/{id}", "p.write"),
            RelayRule("GET", "/legal", "p.read"),
        ),
    )

    @Test
    fun `method 와 경로 패턴이 모두 맞아야 하고 변수 한 칸이 짝 경로에 그대로 들어간다`() {
        val get = ruled.resolve("GET", "/api/v1/ops/pages/ab-1_2.x/erase")!!
        assertEquals("/api/v1/admin/pages/ab-1_2.x/erase", get.target)
        assertEquals("p.read", get.permission)
        assertEquals("p.danger", ruled.resolve("POST", "/api/v1/ops/pages/ab/erase")!!.permission)
        assertEquals("/api/v1/admin/catalog/themes/t_1", ruled.resolve("PUT", "/api/v1/ops/catalog/themes/t_1")!!.target)
        assertEquals("p.read", ruled.resolve("HEAD", "/api/v1/ops/legal")!!.permission, "HEAD 는 GET 규칙을 따른다")
    }

    @Test
    fun `변수 한 칸 규칙은 빈 꼬리와 맞지 않는다`() {
        assertEquals(false, RelayRule("GET", "/{id}", "p.read").matches("GET", ""))
        assertEquals(true, RelayRule("GET", "/{id}", "p.read").matches("GET", "/ab"))
    }

    @Test
    fun `규칙에 없는 method · 경로 · 변수 칸 수와 새는 경로는 null`() {
        listOf(
            "DELETE" to "/api/v1/ops/pages/ab/erase", "PUT" to "/api/v1/ops/pages/ab/erase", "POST" to "/api/v1/ops/legal",
            "GET" to "/api/v1/ops-x/legal", "GET" to "/api/v1/admin/legal",
            "GET" to "/api/v1/ops/pages/erase", "GET" to "/api/v1/ops/pages/a/b/erase", "GET" to "/api/v1/ops/pages/ab/erase/x",
            "GET" to "/api/v1/ops/pages//erase", "GET" to "/api/v1/ops/pages/../erase", "GET" to "/api/v1/ops/pages/./erase",
            "GET" to "/api/v1/ops/pages/%2e%2e/erase", "GET" to "/api/v1/ops/pages/%252e%252e/erase", "GET" to "/api/v1/ops/pages/a%2Fb/erase",
            "GET" to "/api/v1/ops/pages/a\\b/erase", "GET" to "/api/v1/ops/pages/a;b/erase", "GET" to "/api/v1/ops/pages/a?b/erase",
            "GET" to "/api/v1/ops/pages/a#b/erase", "GET" to "/api/v1/ops/pages/a b/erase", "GET" to "/api/v1/ops/pages/a\nb/erase",
            "GET" to "/api/v1/ops/pages/가/erase", "GET" to "/api/v1/ops", "GET" to "/api/v1/ops/",
        ).forEach { (method, path) -> assertNull(ruled.resolve(method, path), "$method $path") }
    }
}
