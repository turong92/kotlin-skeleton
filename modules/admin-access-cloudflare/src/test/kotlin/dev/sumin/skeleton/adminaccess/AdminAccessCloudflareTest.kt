package dev.sumin.skeleton.adminaccess

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.adminaccesstest.AdminAccessTestApplication
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

private const val TEAM = "team.cloudflareaccess.com"
private const val AUD = "aud-for-tests"
private const val EMAIL = "owner@example.com"
private const val ADMIN = "/api/v1/admin/ping"
private const val OTHER = "/api/v1/other/ping"
private const val HEADER = "Cf-Access-Jwt-Assertion"

/** 팀 공개키를 내주는 로컬 서버 — [keys] 를 바꾸면 키 회전이다 */
private object Certs {
    @Volatile var keys: List<RSAKey> = listOf(rsa("k1"))
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/certs") { exchange ->
            val body = JWKSet(keys.map { it.toPublicJWK() }).toString().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    val uri = "http://127.0.0.1:${server.address.port}/certs"   // 서버는 시험 JVM 과 함께 내린다
}

private fun rsa(kid: String): RSAKey = RSAKeyGenerator(2048).keyID(kid).generate()

private fun claims(
    email: String? = EMAIL,
    aud: String = AUD,
    issuer: String = "https://$TEAM",
    expires: Instant? = Instant.now().plusSeconds(600),
): JWTClaimsSet = JWTClaimsSet.Builder().issuer(issuer).audience(aud).subject("u1").issueTime(Date.from(Instant.now().minusSeconds(3600)))
    .apply { email?.let { claim("email", it) }; expires?.let { expirationTime(Date.from(it)) } }
    .build()

private fun token(claims: JWTClaimsSet = claims(), key: RSAKey = Certs.keys.first()): String =
    SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims).apply { sign(RSASSASigner(key)) }.serialize()

@TestConfiguration(proxyBeanMethods = false)
class LocalCertsVerifier {
    @Bean
    fun accessTokenVerifier() = AccessTokenVerifier(TEAM, AUD, Certs.uri)
}

private fun MockMvc.getWith(path: String, token: String?, query: String = ""): ResultActionsDsl =
    get(path + query) { token?.let { header(HEADER, it) } }

@SpringBootTest(
    classes = [AdminAccessTestApplication::class],
    properties = ["skeleton.admin-access.team-domain=$TEAM", "skeleton.admin-access.aud=$AUD", "skeleton.admin-access.allowed-emails= Owner@Example.com ,second@example.com", "skeleton.admin-access.allowed-origins=https://console.example.com"],
)
@Import(LocalCertsVerifier::class)
@AutoConfigureMockMvc
class AdminAccessCloudflareTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `an allowed email with a good token is that operator with full access`() {
        mvc.getWith(ADMIN, token(claims(email = "OWNER@example.com"))).andExpect {
            status { isOk() }
            jsonPath("$.name") { value(EMAIL) }
            jsonPath("$.permissions[0]") { value("*") }
            jsonPath("$.permissions.length()") { value(1) }
        }
    }

    @Test
    fun `a decision about another account is left to the app`() {
        mvc.getWith(ADMIN, token(), "?about=someone_else").andExpect { jsonPath("$.permissions[0]") { value("delegate.read") } }
    }

    @Test
    fun `a good token for an email outside the list is 403`() {
        mvc.getWith(ADMIN, token(claims(email = "stranger@example.com"))).andExpect { status { isForbidden() } }
    }

    @Test
    fun `audience issuer expiry signature and email are all required`() {
        val bad = mapOf(
            "other audience" to token(claims(aud = "another-app")),
            "other team" to token(claims(issuer = "https://evil.cloudflareaccess.com")),
            "expired" to token(claims(expires = Instant.now().minusSeconds(600))),
            "no expiry" to token(claims(expires = null)),
            "no email" to token(claims(email = null)),
            "foreign key under a known kid" to token(key = rsa(Certs.keys.first().keyID)),
            "unsigned" to PlainJWT(claims()).serialize(),
            "hmac" to SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims()).apply { sign(MACSigner(ByteArray(32))) }.serialize(),
            "garbage" to "not-a-token",
        )
        bad.forEach { (what, value) ->
            assertEquals(401, mvc.getWith(ADMIN, value).andReturn().response.status, what)
        }
    }

    @Test
    fun `without the access header the app's own rules apply`() {
        mvc.getWith(ADMIN, null).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `the header opens nothing outside the configured paths`() {
        mvc.getWith(OTHER, token()).andExpect { status { isUnauthorized() } }
    }

    /** 시험 앱에는 GET 만 있다 — 문을 지나면 405, 막히면 403 */
    private fun postStatus(vararg headers: Pair<String, String>): Int = mvc.post(ADMIN) {
        header(HEADER, token())
        headers.forEach { (name, value) -> header(name, value) }
    }.andReturn().response.status

    @Test
    fun `a write from another origin is 403 even with a good token`() {
        assertEquals(403, postStatus("Sec-Fetch-Site" to "same-site", "Origin" to "https://other.example.com"))
        assertEquals(403, postStatus("Sec-Fetch-Site" to "cross-site"))
        assertEquals(403, postStatus("Origin" to "https://evil.example.net", "Host" to "app.example.com"))
        assertEquals(403, postStatus("Origin" to "null", "Host" to "app.example.com"))
    }

    @Test
    fun `a write from its own origin, a listed origin or no browser passes`() {
        // 앞단이 Host 를 바꿔 넘겨도(Origin 과 다름) 브라우저가 same-origin 이라고 하면 통과
        assertEquals(405, postStatus("Sec-Fetch-Site" to "same-origin", "Origin" to "https://app.example.com", "Host" to "upstream.internal"))
        assertEquals(405, postStatus("Origin" to "https://app.example.com", "Host" to "app.example.com"))
        assertEquals(405, postStatus("Sec-Fetch-Site" to "same-site", "Origin" to "https://console.example.com"))
        assertEquals(405, postStatus())
    }
}

@SpringBootTest(classes = [AdminAccessTestApplication::class])
@Import(LocalCertsVerifier::class)
@AutoConfigureMockMvc
class AdminAccessOffByDefaultTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `with no team domain and aud the header is ignored`() {
        mvc.getWith(ADMIN, token()).andExpect { status { isUnauthorized() } }
    }
}

class AccessTokenVerifierTest {
    @Test
    fun `a rotated signing key is picked up without a restart`() {
        val before = Certs.keys
        try {
            val verifier = AccessTokenVerifier(TEAM, AUD, Certs.uri)
            assertEquals(EMAIL, verifier.emailOf(token()))
            val old = token()
            Certs.keys = listOf(rsa("k2"))
            assertEquals(EMAIL, verifier.emailOf(token()))
            assertNull(verifier.emailOf(old), "the retired key is no longer accepted")
        } finally {
            Certs.keys = before
        }
    }

    @Test
    fun `a certificate server that never answers does not hold the request`() {
        java.net.ServerSocket(0).use { silent -> // 연결은 받아지지만 답이 없다
            val verifier = AccessTokenVerifier(TEAM, AUD, "http://127.0.0.1:${silent.localPort}/certs")
            val rejected = java.util.concurrent.CompletableFuture.supplyAsync { verifier.emailOf(token()) }
            assertNull(rejected.get(20, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test
    fun `half a configuration or a url as team domain stops startup`() {
        assertFailsWith<IllegalArgumentException> { AdminAccessProperties(teamDomain = TEAM) }
        assertFailsWith<IllegalArgumentException> { AdminAccessProperties(aud = AUD) }
        assertFailsWith<IllegalArgumentException> { AdminAccessProperties(teamDomain = "https://$TEAM", aud = AUD) }
    }
}
