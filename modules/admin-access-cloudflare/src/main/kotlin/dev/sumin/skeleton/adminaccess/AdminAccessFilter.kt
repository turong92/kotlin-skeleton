package dev.sumin.skeleton.adminaccess

import dev.sumin.skeleton.auth.security.AuthErrorWriter
import dev.sumin.skeleton.common.web.RequestPaths
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.net.URI
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 보안 체인 안에서 JWT 필터보다 먼저 서서 `paths` 의 Access 헤더를 읽는다. 헤더가 없으면 아무것도 하지 않는다(앱의 평소 규칙).
 * 토큰이 틀리면 401, 토큰은 맞는데 허용 메일이 아니면 403 — 같이 온 `Authorization` 으로 넘어가지 않는다.
 */
class AdminAccessFilter(
    private val properties: () -> AdminAccessProperties,
    private val verifier: () -> AccessTokenVerifier,
    private val authErrorWriter: AuthErrorWriter,
) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val config = properties()
        val token = request.getHeader(HEADER)
        if (token == null || !config.enabled || config.paths.none { RequestPaths.matches(RequestPaths.pattern(it), request) }) return chain.doFilter(request, response)

        val email = verifier().emailOf(token) ?: return authErrorWriter.writeUnauthorized(response, "Invalid Cloudflare Access token")
        if (!config.allows(email) || isCrossOriginWrite(request, config)) return authErrorWriter.writeForbidden(request, response)

        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = AdminAccessAuthentication(email)
        SecurityContextHolder.setContext(context)
        chain.doFilter(request, response)
    }

    /**
     * CSRF — Access 로그인은 쿠키라 다른 출처의 페이지가 보낸 쓰기에도 헤더가 붙는다. 브라우저의 `Sec-Fetch-Site` 를 먼저 보고(앞단이 Host 를 바꿔도 맞다),
     * 없으면 `Origin` 을 `Host` 와 비교한다. 둘 다 없으면 브라우저가 아니다.
     */
    private fun isCrossOriginWrite(request: HttpServletRequest, config: AdminAccessProperties): Boolean {
        if (request.method in SAFE_METHODS) return false
        val origin = request.getHeader("Origin")
        if (origin != null && origin in config.allowedOrigins) return false
        val site = request.getHeader("Sec-Fetch-Site")
        if (site != null) return site != "same-origin" && site != "none"
        if (origin == null) return false
        val authority = runCatching { URI(origin).authority }.getOrNull()
        return authority == null || !authority.equals(request.getHeader("Host"), ignoreCase = true)
    }

    private companion object {
        const val HEADER = "Cf-Access-Jwt-Assertion"
        val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS")
    }
}
