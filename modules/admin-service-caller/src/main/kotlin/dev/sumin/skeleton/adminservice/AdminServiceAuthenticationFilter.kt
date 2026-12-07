package dev.sumin.skeleton.adminservice

import dev.sumin.skeleton.auth.security.AuthErrorWriter
import dev.sumin.skeleton.common.web.RequestPaths
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.security.MessageDigest
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 보안 체인 안에서 JWT 필터보다 먼저 서서 서비스 헤더를 읽는다. 통하는 경로는 설정의 `paths` 뿐 - 다른 경로의 헤더는 보지 않는다.
 * 토큰이 틀리거나 운영자 표시가 비면 401. 기능이 꺼져 있으면(토큰 · 계정 id 가 비면) 헤더는 없는 것으로 친다.
 */
class AdminServiceAuthenticationFilter(
    private val properties: () -> AdminServiceProperties,
    private val authErrorWriter: AuthErrorWriter,
) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val config = properties()
        val presented = request.getHeader(AdminServiceHeaders.TOKEN)
        if (presented == null || !config.enabled || config.paths.none { RequestPaths.matches(RequestPaths.pattern(it), request) }) return chain.doFilter(request, response)

        if (!sameSecret(presented, config.token)) return authErrorWriter.writeUnauthorized(response, "Invalid service token")
        val operator = request.getHeader(AdminServiceHeaders.OPERATOR)?.trim().orEmpty()
        if (operator.isEmpty()) return authErrorWriter.writeUnauthorized(response, "Operator is required")

        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = AdminServiceAuthentication(config.accountId, operator)
        SecurityContextHolder.setContext(context)
        log.info("Admin service call operator={} {} {}", operator.take(200).replace(CONTROL, "_"), request.method, request.requestURI)
        chain.doFilter(request, response)
    }

    /** 상수 시간 비교 — 길이가 달라도 같은 길이의 해시끼리 비교한다 */
    private fun sameSecret(presented: String, expected: String): Boolean {
        val sha = MessageDigest.getInstance("SHA-256")
        return MessageDigest.isEqual(sha.digest(presented.toByteArray()), sha.digest(expected.toByteArray()))
    }

    private companion object {
        val CONTROL = Regex("\\p{Cntrl}")
        val log = LoggerFactory.getLogger(AdminServiceAuthenticationFilter::class.java)
    }
}
