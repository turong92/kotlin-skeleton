package dev.sumin.skeleton.adminaccess

import dev.sumin.skeleton.auth.security.AuthErrorWriter
import dev.sumin.skeleton.common.web.RequestPaths
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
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
        if (!config.allows(email)) return authErrorWriter.writeForbidden(request, response)

        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = AdminAccessAuthentication(email)
        SecurityContextHolder.setContext(context)
        chain.doFilter(request, response)
    }

    private companion object {
        const val HEADER = "Cf-Access-Jwt-Assertion"
    }
}
