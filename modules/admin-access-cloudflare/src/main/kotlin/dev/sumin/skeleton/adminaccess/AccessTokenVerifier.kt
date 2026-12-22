package dev.sumin.skeleton.adminaccess

import java.time.Duration
import org.slf4j.LoggerFactory
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestTemplate
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder

/**
 * `Cf-Access-Jwt-Assertion` 검증: RS256 서명(팀 공개키) · 발급자 · AUD · 만료(필수). 공개키는 라이브러리가 캐시하고, 모르는 `kid` 가 오면 다시 받는다(키 회전).
 */
class AccessTokenVerifier(
    teamDomain: String,
    aud: String,
    jwksUri: String = "https://$teamDomain/cdn-cgi/access/certs",
) {
    // 꺼진 앱에서도 빈은 생긴다 — 디코더는 처음 검증할 때 만든다
    private val decoder by lazy {
        // 기본 RestTemplate 은 시간 상한이 없다 — 공개키 서버가 답을 안 하면 요청 스레드가 묶인다
        val http = RestTemplate(SimpleClientHttpRequestFactory().apply { setConnectTimeout(JWKS_TIMEOUT); setReadTimeout(JWKS_TIMEOUT) })
        NimbusJwtDecoder.withJwkSetUri(jwksUri).restOperations(http).build().apply {
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    JwtTimestampValidator(),
                    JwtIssuerValidator("https://$teamDomain"),
                    required("The audience is invalid") { it.audience?.contains(aud) == true },
                    required("The expiry is missing") { it.expiresAt != null },
                ),
            )
        }
    }

    /** 토큰이 맞으면 메일, 아니면 null. 토큰 원문 · 클레임은 로그에 남기지 않는다 */
    fun emailOf(token: String): String? {
        val jwt = try {
            decoder.decode(token)
        } catch (e: JwtException) {
            // 잘못된 토큰도 공개키를 못 받은 것도 여기로 온다 — 운영에서 가려낼 수 있게 종류와 원인만 적는다
            log.warn("Cloudflare Access token rejected ({}: {})", e.javaClass.simpleName, e.cause?.javaClass?.simpleName)
            return null
        }
        return jwt.getClaimAsString("email")?.takeIf { it.isNotBlank() }?.let(AdminAccessProperties::normalize)
    }

    private fun required(message: String, check: (Jwt) -> Boolean) = OAuth2TokenValidator<Jwt> { jwt ->
        if (check(jwt)) OAuth2TokenValidatorResult.success()
        else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", message, null))
    }

    private companion object {
        val JWKS_TIMEOUT: Duration = Duration.ofSeconds(5)
        val log = LoggerFactory.getLogger(AccessTokenVerifier::class.java)
    }
}
