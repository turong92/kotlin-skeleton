package dev.sumin.skeleton.account.web

import com.jayway.jsonpath.JsonPath
import dev.sumin.skeleton.account.AccountRepository
import dev.sumin.skeleton.account.FakePasswordRules
import dev.sumin.skeleton.account.PasswordRules
import dev.sumin.skeleton.account.RecordingMailer
import dev.sumin.skeleton.accounttest.AccountFixtures
import dev.sumin.skeleton.accounttest.AccountTestBeans
import dev.sumin.skeleton.accounttest.AccountWebTestApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@TestConfiguration(proxyBeanMethods = false)
class PasswordRulesBeans {
    @Bean fun fakePasswordRules(): PasswordRules = FakePasswordRules()
}

private const val ADMIN_PROPS_1 = "skeleton.account.mail.link-base-url=https://app.example.com"
private const val ADMIN_PROPS_2 = "skeleton.account.password.bcrypt-strength=4"

/** 계정 만들기 — 비밀번호 해시 · 규칙 두 포트가 다 있을 때만 열린다. 전권(`*`)이나 `account.create` 를 가진 운영자만 */
@SpringBootTest(
    classes = [AccountWebTestApplication::class],
    properties = [
        ADMIN_PROPS_1, ADMIN_PROPS_2,
        "skeleton.authz.roles.ADMIN=*",
        "skeleton.authz.roles.SUPPORT=account.read",
        "skeleton.authz.roles.CREATOR=account.create",
        "skeleton.account.admin.enabled=true",
        "skeleton.account.bootstrap.admin-email=boss@example.com",
    ],
)
@AutoConfigureMockMvc
@Import(AccountTestBeans::class, PasswordRulesBeans::class)
class AdminCreateAccountWebTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var mail: RecordingMailer
    @Autowired lateinit var fixtures: AccountFixtures
    @Autowired lateinit var accounts: AccountRepository

    private val json = MediaType.APPLICATION_JSON
    private fun unique() = "t${System.nanoTime()}@example.com"

    @BeforeEach fun clear() { mail.sent.clear() }

    private fun boss(): String {
        if (accounts.findByEmail("boss@example.com") == null) fixtures.create("boss@example.com")
        return fixtures.bearer("boss@example.com")
    }

    private fun create(auth: String?, email: String, password: String = "tangerine-42-moon") =
        mvc.perform(
            post("/api/v1/admin/accounts").contentType(json).content("""{"email":"$email","password":"$password"}""")
                .apply { if (auth != null) header("Authorization", auth) },
        )

    @Test
    fun `creates a verified account - 201 with Location, default role, and the password is nowhere in the response`() {
        val email = unique()
        val body = create(boss(), email).andExpect(status().isCreated).andReturn().response.let {
            assertTrue(it.getHeader("Location")!!.startsWith("/api/v1/admin/accounts/acc_"))
            it.contentAsString
        }
        assertEquals(email, JsonPath.read<String>(body, "$.value.email"))
        assertEquals(listOf("USER"), JsonPath.read<List<String>>(body, "$.value.roles"))
        assertTrue(!body.contains("tangerine"))
        val stored = assertNotNull(accounts.findByEmail(email))
        assertTrue(stored.emailVerified)
        assertTrue(mail.sent.isEmpty(), "no verification mail: the operator vouched for the address")
    }

    @Test
    fun `an existing address is 409 and a password the rules refuse is 400 with the violations`() {
        val boss = boss()
        val email = unique()
        create(boss, email).andExpect(status().isCreated)
        create(boss, email).andExpect(status().isConflict)

        val refused = create(boss, unique(), "short").andExpect(status().isBadRequest).andReturn().response.contentAsString
        assertTrue(refused.contains("TOO_SHORT"), refused)
        create(boss, "not-an-email").andExpect(status().isBadRequest)
    }

    @Test
    fun `a blocked address is 409`() {
        val boss = boss()
        val victim = unique()
        val id = fixtures.create(victim).id
        mvc.perform(post("/api/v1/admin/accounts/$id/suspend").header("Authorization", boss)).andExpect(status().isNoContent)
        mvc.perform(post("/api/v1/admin/accounts/$id/erase").header("Authorization", boss)).andExpect(status().isNoContent)
        create(boss, victim).andExpect(status().isConflict)
    }

    @Test
    fun `only account create may create - a reader and a plain user get 403, anonymous 401, and nothing is written`() {
        val boss = boss()
        val readerEmail = unique()
        val readerId = fixtures.create(readerEmail).id
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/admin/accounts/$readerId/roles/SUPPORT").header("Authorization", boss)).andExpect(status().isNoContent)
        val target = unique()
        val plainEmail = unique().also { fixtures.create(it) }

        create(fixtures.bearer(readerEmail), target).andExpect(status().isForbidden)
        create(fixtures.bearer(plainEmail), target).andExpect(status().isForbidden)
        create(null, target).andExpect(status().isUnauthorized)
        assertNull(accounts.findByEmail(target))

        val creatorEmail = unique()
        val creatorId = fixtures.create(creatorEmail).id
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/admin/accounts/$creatorId/roles/CREATOR").header("Authorization", boss)).andExpect(status().isNoContent)
        create(fixtures.bearer(creatorEmail), target).andExpect(status().isCreated)
    }
}

/** 두 포트 중 하나라도 없으면(여기서는 규칙 포트가 없다) 계정 만들기 경로가 없다 — 기본 구성은 지금 그대로 */
@SpringBootTest(
    classes = [AccountWebTestApplication::class],
    properties = [
        ADMIN_PROPS_1, ADMIN_PROPS_2,
        "skeleton.authz.roles.ADMIN=*",
        "skeleton.account.admin.enabled=true",
        "skeleton.account.bootstrap.admin-email=boss@example.com",
    ],
)
@AutoConfigureMockMvc
@Import(AccountTestBeans::class)
class AdminCreateAccountAbsentWebTest {
    @Autowired lateinit var accounts: AccountRepository
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var fixtures: AccountFixtures

    @Test
    fun `without the rules port there is no create handler - 405 because GET on the same path exists (not 404), and nothing is created`() {
        fixtures.create("boss@example.com")
        mvc.perform(
            post("/api/v1/admin/accounts").contentType(MediaType.APPLICATION_JSON).content("""{"email":"a@example.com","password":"tangerine-42-moon"}""")
                .header("Authorization", fixtures.bearer("boss@example.com")),
        ).andExpect(status().isMethodNotAllowed)
        assertNull(accounts.findByEmail("a@example.com"))
    }
}
