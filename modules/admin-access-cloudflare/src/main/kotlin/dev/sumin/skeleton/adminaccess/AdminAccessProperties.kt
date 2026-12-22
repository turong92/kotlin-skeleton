package dev.sumin.skeleton.adminaccess

import java.util.Locale
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Cloudflare Access 가 앞에 선 운영 경로의 문. 모듈 기본은 꺼짐 — [teamDomain] 과 [aud] 를 모두 주면 켜지고, 하나만 주면 기동이 실패한다.
 * ```yaml
 * skeleton:
 *   admin-access:
 *     team-domain: ${ADMIN_ACCESS_TEAM_DOMAIN:}       # <팀>.cloudflareaccess.com (https:// 없이)
 *     aud: ${ADMIN_ACCESS_AUD:}                       # Access 애플리케이션의 AUD 태그
 *     allowed-emails: ${ADMIN_ACCESS_ALLOWED_EMAILS:} # 운영자 메일(쉼표). 비면 아무도 못 들어온다
 *     paths: [/api/v1/admin/&#42;&#42;]               # Access 헤더를 읽는 경로(PathPattern) - 기본값
 *     allowed-origins: []                             # 화면이 API 와 다른 출처일 때만(https://console.example.com)
 * ```
 */
@ConfigurationProperties("skeleton.admin-access")
data class AdminAccessProperties(
    val teamDomain: String = "",
    val aud: String = "",
    val allowedEmails: Set<String> = emptySet(),
    val paths: List<String> = listOf("/api/v1/admin/**"),
    /** 쓰기 요청을 받아 줄 다른 출처(`scheme://host[:port]`). 자기 출처는 적지 않아도 된다 */
    val allowedOrigins: Set<String> = emptySet(),
) {
    init {
        require(teamDomain.isBlank() == aud.isBlank()) { "skeleton.admin-access.team-domain and aud must be set together (or both left empty)" }
        require('/' !in teamDomain && ':' !in teamDomain) { "skeleton.admin-access.team-domain must be a bare host name (<team>.cloudflareaccess.com)" }
    }

    val enabled: Boolean get() = teamDomain.isNotBlank()

    private val owners = allowedEmails.map(::normalize).filterTo(HashSet()) { it.isNotEmpty() }

    fun allows(email: String): Boolean = normalize(email) in owners

    /** 메일은 로그 · 바인딩 오류 · 액추에이터에 싣지 않는다 */
    override fun toString() = "AdminAccessProperties(teamDomain=$teamDomain, aud=$aud, allowedEmails=${owners.size}, paths=$paths)"

    companion object {
        fun normalize(email: String): String = email.trim().lowercase(Locale.ROOT)
    }
}
