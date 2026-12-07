package dev.sumin.skeleton.adminservice

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.sumin.skeleton.adminservicetest.AdminServiceTestApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get

private const val TOKEN = "service-token-for-tests-0123456789"
private const val ADMIN = "/api/v1/admin/ping"
private const val OTHER = "/api/v1/other/ping"

private fun MockMvc.getWith(path: String, token: String? = TOKEN, operator: String? = "ops@example.com", query: String = ""): ResultActionsDsl =
    get(path + query) {
        token?.let { header("X-Admin-Service-Token", it) }
        operator?.let { header("X-Admin-Operator", it) }
    }

private const val ON = "skeleton.admin-service.token=$TOKEN"
private const val ACCOUNT = "skeleton.admin-service.account-id=svc_account"
private const val PERMS = "skeleton.admin-service.permissions=story.manage,notice.send"

/** 켜진 상태 — 토큰 · 계정 id · 권한 목록이 있다 */
@SpringBootTest(classes = [AdminServiceTestApplication::class], properties = [ON, ACCOUNT, PERMS])
@AutoConfigureMockMvc
class AdminServiceCallerTest {
    @Autowired lateinit var mvc: MockMvc
    private val appender = ListAppender<ILoggingEvent>()
    private val rootLogger = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger

    @BeforeEach
    fun capture() {
        appender.start()
        rootLogger.addAppender(appender)
    }

    @AfterEach
    fun release() {
        rootLogger.detachAppender(appender)
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `the right token with an operator is the configured account with exactly the configured permissions`() {
        mvc.getWith(ADMIN).andExpect {
            status { isOk() }
            jsonPath("$.name") { value("svc_account") }
            jsonPath("$.type") { value("AdminServiceAuthentication") }
            jsonPath("$.permissions[0]") { value("notice.send") }
            jsonPath("$.permissions[1]") { value("story.manage") }
            jsonPath("$.permissions.length()") { value(2) }
        }
    }

    @Test
    fun `a decision about another account is left to the app`() {
        mvc.getWith(ADMIN, query = "?about=someone_else").andExpect { status { isOk() }; jsonPath("$.permissions[0]") { value("delegate.read") }; jsonPath("$.permissions.length()") { value(1) } }
    }

    @Test
    fun `a wrong token is 401 whatever its length`() {
        mvc.getWith(ADMIN, token = "nope").andExpect { status { isUnauthorized() } }
        mvc.getWith(ADMIN, token = TOKEN.dropLast(1)).andExpect { status { isUnauthorized() } }
        mvc.getWith(ADMIN, token = TOKEN + "x").andExpect { status { isUnauthorized() } }
        mvc.getWith(ADMIN, token = TOKEN.repeat(50)).andExpect { status { isUnauthorized() } }
        mvc.getWith(ADMIN, token = "").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a missing or blank operator is 401`() {
        mvc.getWith(ADMIN, operator = null).andExpect { status { isUnauthorized() } }
        mvc.getWith(ADMIN, operator = "  ").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `no service header means the ordinary rules still apply`() {
        mvc.getWith(ADMIN, token = null, operator = null).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `the header is void outside the configured paths`() {
        // 경로 안에서는 필터가 헤더를 읽어 「서비스 토큰」 사유로 거절하고, 경로 밖에서는 필터가 헤더를 보지 않아 사유 없는 평소 401 이다
        val inside = mvc.getWith(ADMIN, token = "nope").andReturn().response
        val outside = mvc.getWith(OTHER, token = "nope").andReturn().response
        assertEquals(401, inside.status)
        assertTrue("Invalid service token" in inside.contentAsString)
        assertEquals(401, outside.status)
        assertFalse("Invalid service token" in outside.contentAsString)
        mvc.getWith(OTHER).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `permissions may never include the all-permissions key`() {
        assertFailsWith<IllegalArgumentException> { AdminServiceProperties(token = TOKEN, accountId = "svc_account", permissions = setOf("story.manage", "*")) }
    }

    @Test
    fun `the operator is logged and the token never is`() {
        mvc.getWith(ADMIN, operator = "ops@example.com").andExpect { status { isOk() } }
        mvc.getWith(ADMIN, token = "wrong-" + TOKEN).andExpect { status { isUnauthorized() } }
        val lines = appender.list.map { it.formattedMessage }
        assertTrue(lines.any { "ops@example.com" in it }, "the operator should be in the log")
        assertFalse(lines.any { TOKEN in it }, "the token leaked into the log")
    }

    @Test
    fun `the properties never print the token`() {
        assertFalse(AdminServiceProperties(token = TOKEN, accountId = "svc_account").toString().contains(TOKEN))
    }
}

/** 기본(설정 없음) — 헤더는 아무것도 열지 않는다 */
@SpringBootTest(classes = [AdminServiceTestApplication::class])
@AutoConfigureMockMvc
class AdminServiceOffByDefaultTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `without a configured token the header opens nothing`() {
        mvc.getWith(ADMIN).andExpect { status { isUnauthorized() } }
        mvc.getWith(ADMIN, token = "").andExpect { status { isUnauthorized() } }
        assertFalse(AdminServiceProperties().enabled)
    }
}

/** 토큰만 있고 계정 id 가 없으면 꺼진다 */
@SpringBootTest(classes = [AdminServiceTestApplication::class], properties = [ON])
@AutoConfigureMockMvc
class AdminServiceNoAccountTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `a token without an account id is off`() {
        mvc.getWith(ADMIN).andExpect { status { isUnauthorized() } }
        assertEquals(false, AdminServiceProperties(token = TOKEN).enabled)
    }
}

/** 경로를 바꾼다 */
@SpringBootTest(classes = [AdminServiceTestApplication::class], properties = [ON, ACCOUNT, "skeleton.admin-service.paths=/api/v1/other/**"])
@AutoConfigureMockMvc
class AdminServicePathsTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `only the configured paths take the header`() {
        mvc.getWith(OTHER).andExpect { status { isOk() }; jsonPath("$.name") { value("svc_account") } }
        mvc.getWith(ADMIN).andExpect { status { isUnauthorized() } }
    }
}

/** 권한 목록을 안 주면 서비스 자격은 아무 권한도 없다 — 앱의 판정(역할)으로 새지 않는다 */
@SpringBootTest(classes = [AdminServiceTestApplication::class], properties = [ON, ACCOUNT])
@AutoConfigureMockMvc
class AdminServiceNoPermissionsTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `with no permissions configured the caller holds none`() {
        mvc.getWith(ADMIN).andExpect { status { isOk() }; jsonPath("$.permissions.length()") { value(0) } }
    }
}
