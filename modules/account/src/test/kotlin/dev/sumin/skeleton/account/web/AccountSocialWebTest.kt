package dev.sumin.skeleton.account.web

import com.jayway.jsonpath.JsonPath
import dev.sumin.skeleton.account.RecordingMailer
import dev.sumin.skeleton.account.mail.MailKind
import dev.sumin.skeleton.accounttest.AccountTestBeans
import dev.sumin.skeleton.accounttest.AccountWebTestApplication
import dev.sumin.skeleton.accounttest.FakeSocialBeans
import kotlin.test.Test
import kotlin.test.assertEquals
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest(
    classes = [AccountWebTestApplication::class],
    properties = [
        "skeleton.account.mail.link-base-url=https://app.example.com",
        "skeleton.account.password.bcrypt-strength=4",
        "skeleton.account.social.sign-up=true",
        "skeleton.account.deletion.social-reauth=true",
        "skeleton.auth-social.providers.fakeidp.enabled=true",
        "skeleton.auth-social.providers.fakeidp2.enabled=true",
    ],
)
@AutoConfigureMockMvc
@Import(AccountTestBeans::class, FakeSocialBeans::class)
class AccountSocialWebTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var mail: RecordingMailer
    @Autowired lateinit var fixtures: dev.sumin.skeleton.accounttest.AccountFixtures

    private fun json(code: String) = """{"authorizationCode":"$code"}"""
    private fun jsonWithPassword(code: String) = """{"authorizationCode":"$code","currentPassword":"tangerine-42-moon"}"""
    private fun social(code: String) = mvc.perform(post("/api/v1/auth/social/fakeidp/login").contentType(MediaType.APPLICATION_JSON).content(json(code)))
    private fun bearer(r: MvcResult) = "Bearer " + JsonPath.read<String>(r.response.contentAsString, "$.value.accessToken")

    private fun passwordAccount(email: String): String {
        mail.sent.clear()
        fixtures.create(email)
        return fixtures.bearer(email)
    }

    @Test
    fun `the public methods listing says what the frontend can offer - cache friendly, no secrets, nothing about any account`() {
        val r = mvc.perform(get("/api/v1/auth/methods")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.methods[0]").value("password"))
            .andExpect(jsonPath("$.value.signUp.password").value(true))
            .andExpect(jsonPath("$.value.signUp.emailVerification").value(true))
            .andExpect(jsonPath("$.value.signUp.social").value(true))
            .andExpect(jsonPath("$.value.captchaRequired").value(false))
            .andExpect(jsonPath("$.value.social[0].provider").value("fakeidp"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", "max-age=300, public"))
            .andReturn()
        val body = r.response.contentAsString
        assertEquals(false, listOf("secret", "clientSecret", "password\":\"", "@").any { it in body }, body)
    }

    @Test
    fun `the methods listing tells which providers take a native app token`() {
        mvc.perform(get("/api/v1/auth/methods")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.social[?(@.provider=='fakeidp')].nativeToken").value("id_token"))
            .andExpect(jsonPath("$.value.social[?(@.provider=='fakeidp2')].nativeToken").value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())))
    }

    private fun token(provider: String, body: String) = mvc.perform(post("/api/v1/auth/social/$provider/token").contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `an app token signs in to the same account as the code of the same provider user, and it is a public path`() {
        val byCode = social("c-new").andExpect(status().isOk).andReturn()
        val byToken = token("fakeidp", """{"idToken":"t-new"}""").andExpect(status().isOk).andReturn()   // Authorization 머리글 없이 열려 있다
        assertEquals(JsonPath.read<String>(byCode.response.contentAsString, "$.value.principal.accountId"), JsonPath.read<String>(byToken.response.contentAsString, "$.value.principal.accountId"))
    }

    @Test
    fun `the app token route answers the card of errors - 400 for fields, 401 for a rejected token, 404 for no entrance`() {
        token("fakeidp", """{}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        token("fakeidp", """{"accessToken":"t-new"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        token("fakeidp", """{"idToken":"t-new","accessToken":"t-new"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        token("fakeidp", """{"idToken":"garbage"}""").andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("AUTH.SOCIAL_ID_TOKEN_INVALID"))
        token("fakeidp2", """{"idToken":"t-new"}""").andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("AUTH_SOCIAL.PROVIDER_NOT_FOUND"))
        token("nobody", """{"idToken":"t-new"}""").andExpect(status().isNotFound)
    }

    @Test
    fun `a first social sign-in creates an account and the next one finds it`() {
        val first = social("c-new").andExpect(status().isOk).andReturn()
        val second = social("c-new").andExpect(status().isOk).andReturn()
        assertEquals(JsonPath.read<String>(first.response.contentAsString, "$.value.principal.accountId"), JsonPath.read<String>(second.response.contentAsString, "$.value.principal.accountId"))
        assertEquals("social-new@example.com", JsonPath.read<String>(first.response.contentAsString, "$.value.principal.email"))
    }

    @Test
    fun `a provider email matching an existing account is a 409 and nothing is linked`() {
        passwordAccount("taken@example.com")
        social("c-conflict").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ACCOUNT.SOCIAL_EMAIL_CONFLICT"))
    }

    @Test
    fun `an unverified provider email neither conflicts nor reserves the address`() {
        passwordAccount("victim@example.com")
        social("c-unverified").andExpect(status().isOk).andExpect(jsonPath("$.value.principal.email").value(""))
    }

    @Test
    fun `a wrong authorization code is the existing 401`() {
        social("garbage").andExpect(status().isUnauthorized)
    }

    @Test
    fun `a signed-in user links a provider, sees it listed, and a second account cannot take it`() {
        val me = passwordAccount("linker@example.com")
        val auth = me
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(jsonWithPassword("c-link")))
            .andExpect(status().isCreated).andExpect(jsonPath("$.value.method").value("fakeidp"))
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(jsonWithPassword("c-link")))
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ACCOUNT.IDENTITY_EXISTS"))
        mvc.perform(get("/api/v1/account/identities").header("Authorization", auth)).andExpect(status().isOk).andExpect(jsonPath("$.values.length()").value(2))

        val other = passwordAccount("other-user@example.com")
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", other).contentType(MediaType.APPLICATION_JSON).content(jsonWithPassword("c-link")))
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ACCOUNT.IDENTITY_TAKEN"))

        // social sign-in now reaches the linked account, and unlinking leaves the password
        social("c-link").andExpect(status().isOk).andExpect(jsonPath("$.value.principal.email").value("linker@example.com"))
        val id = JsonPath.read<List<String>>(mvc.perform(get("/api/v1/account/identities").header("Authorization", auth)).andReturn().response.contentAsString, "$.values[?(@.method=='fakeidp')].id").first()
        mvc.perform(delete("/api/v1/account/identities/$id").header("Authorization", auth)).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.CURRENT_PASSWORD_INVALID"))
        mvc.perform(delete("/api/v1/account/identities/$id").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"currentPassword":"tangerine-42-moon"}""")).andExpect(status().isNoContent)
        social("c-link").andExpect(status().isOk)   // c-link's email now belongs to nobody and sign-up is open: a fresh account, not the old one
    }

    @Test
    fun `linking an unknown provider is the provider-not-found error and linking needs a login`() {
        val auth = passwordAccount("nolink@example.com")
        mvc.perform(post("/api/v1/account/identities/social/myspace").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(jsonWithPassword("c-link")))
            .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("AUTH_SOCIAL.PROVIDER_NOT_FOUND"))
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").contentType(MediaType.APPLICATION_JSON).content(json("c-link"))).andExpect(status().isUnauthorized)
    }

    @Test
    fun `linking needs the current password - a code obtained by someone else cannot be attached to my account (login CSRF)`() {
        val auth = passwordAccount("csrf-victim@example.com")
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(json("c-link")))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.CURRENT_PASSWORD_INVALID"))
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"authorizationCode":"c-link","currentPassword":"not-the-password-1"}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.CURRENT_PASSWORD_INVALID"))
        mvc.perform(get("/api/v1/account/identities").header("Authorization", auth)).andExpect(jsonPath("$.values.length()").value(1))
    }

    @Test
    fun `an account without a password links only after the mailed code, entered in the same session, and the account's address is told`() {
        val auth = bearer(social("c-new").andExpect(status().isOk).andReturn())   // a social-only account (no password)
        mail.sent.clear()
        mvc.perform(post("/api/v1/account/identities/social/fakeidp2").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(json("c-link")))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_REQUIRED"))
        mvc.perform(post("/api/v1/account/reauth/confirmation").header("Authorization", auth)).andExpect(status().isAccepted).andExpect(jsonPath("$.value.status").value("ACCEPTED"))
        val code = mail.of(MailKind.REAUTH_CODE).single().vars.getValue("code")
        val wrong = if (code == "000000") "000001" else "000000"
        mvc.perform(post("/api/v1/account/identities/social/fakeidp2").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"authorizationCode":"c-link","confirmationCode":"$wrong"}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.CODE_INVALID")).andExpect(jsonPath("$.data.attemptsLeft").value(4))
        // the code passes: the second provider is linked
        mvc.perform(post("/api/v1/account/identities/social/fakeidp2").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"authorizationCode":"c-link","confirmationCode":"$code"}"""))
            .andExpect(status().isCreated)
        assertEquals(1, mail.of(MailKind.IDENTITY_LINKED_NOTICE).size)
        // a provider the account already has is refused before any proof is asked for
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(json("c-link")))
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ACCOUNT.IDENTITY_EXISTS"))
    }

    @Test
    fun `an account without an email (unverified provider address) re-authenticates with a fresh code of its own provider account - to delete itself too`() {
        val auth = bearer(social("c-noemail-del").andExpect(status().isOk).andReturn())    // email = null: the provider did not vouch for the address
        val own = """{"provider":"fakeidp","authorizationCode":"c-noemail-del"}"""
        mvc.perform(post("/api/v1/account/delete").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_REQUIRED"))
        // a code that belongs to a provider account of ANOTHER account proves nothing
        social("c-third").andExpect(status().isOk)
        mvc.perform(post("/api/v1/account/delete").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("""{"socialReauth":{"provider":"fakeidp","authorizationCode":"c-third"}}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_FAILED"))
        mvc.perform(post("/api/v1/account/delete").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("""{"socialReauth":{"provider":"fakeidp","authorizationCode":"garbage"}}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_FAILED"))
        mvc.perform(post("/api/v1/account/delete").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("""{"socialReauth":$own}"""))
            .andExpect(status().isAccepted).andExpect(jsonPath("$.value.status").value("DELETION_SCHEDULED"))
    }

    @Test
    fun `delete-reauth checks the social code first and hands out a ticket that one delete spends`() {
        val auth = bearer(social("c-noemail-ticket").andExpect(status().isOk).andReturn())
        mvc.perform(post("/api/v1/account/delete/reauth").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest)
        mvc.perform(post("/api/v1/account/delete/reauth").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"socialReauth":{"provider":"fakeidp","authorizationCode":"c-third"}}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_FAILED"))
        val r = mvc.perform(post("/api/v1/account/delete/reauth").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"socialReauth":{"provider":"fakeidp","authorizationCode":"c-noemail-ticket"}}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.value.expiresAt").exists()).andReturn()
        val ticket = JsonPath.read<String>(r.response.contentAsString, "$.value.deletionTicket")
        mvc.perform(get("/api/v1/account/me").header("Authorization", auth)).andExpect(status().isOk)   // nothing deleted yet
        val del = """{"deletionTicket":"$ticket"}"""
        mvc.perform(post("/api/v1/account/delete").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(del))
            .andExpect(status().isAccepted).andExpect(jsonPath("$.value.status").value("DELETION_SCHEDULED"))
    }

    @Test
    fun `an account without an email also needs the fresh provider code to change its email or link another provider`() {
        val auth = bearer(social("c-noemail-chg").andExpect(status().isOk).andReturn())
        mvc.perform(post("/api/v1/account/email/change").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("""{"newEmail":"first-address@example.com"}"""))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_REQUIRED"))
        mvc.perform(post("/api/v1/account/email/change").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("""{"newEmail":"first-address@example.com","socialReauth":{"provider":"fakeidp","authorizationCode":"c-noemail-chg"}}"""))
            .andExpect(status().isAccepted)
        assertEquals("first-address@example.com", mail.of(MailKind.EMAIL_CHANGE_CODE).last().to)
        mvc.perform(post("/api/v1/account/identities/social/fakeidp2").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("""{"authorizationCode":"c-link"}"""))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_REQUIRED"))
    }

    @Test
    fun `a link by a password account mails a notice to the account address`() {
        val auth = passwordAccount("notice-me@example.com")
        mail.sent.clear()
        mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(jsonWithPassword("c-other"))).andExpect(status().isCreated)
        assertEquals("notice-me@example.com", mail.of(MailKind.IDENTITY_LINKED_NOTICE).single().to)
    }

    private fun idLink(auth: String, body: String) = mvc.perform(post("/api/v1/account/identities/social/fakeidp").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
    private fun deleteWith(auth: String, social: String) = mvc.perform(post("/api/v1/account/delete").header("Authorization", auth).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("""{"socialReauth":$social}"""))

    @Test
    fun `an app id token links a provider account, and another account cannot take it with the same token`() {
        val me = passwordAccount("native-linker@example.com")
        idLink(me, """{"idToken":"t-noemail-natlink","currentPassword":"tangerine-42-moon"}""")
            .andExpect(status().isCreated).andExpect(jsonPath("$.value.method").value("fakeidp"))
        val other = passwordAccount("native-other@example.com")
        idLink(other, """{"idToken":"t-noemail-natlink","currentPassword":"tangerine-42-moon"}""")
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ACCOUNT.IDENTITY_TAKEN"))
        idLink(other, """{"idToken":"t-noemail-natlink","currentPassword":"wrong-password-1"}""")
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.CURRENT_PASSWORD_INVALID"))
        idLink(other, """{"idToken":"forged","currentPassword":"tangerine-42-moon"}""").andExpect(status().isUnauthorized)
    }

    @Test
    fun `linking takes exactly one of authorizationCode, idToken and accessToken`() {
        val auth = passwordAccount("native-one-of@example.com")
        idLink(auth, """{"currentPassword":"tangerine-42-moon"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        idLink(auth, """{"authorizationCode":"c-link","idToken":"t-noemail-natlink","currentPassword":"tangerine-42-moon"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        idLink(auth, """{"accessToken":"a-1","currentPassword":"tangerine-42-moon"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        mvc.perform(get("/api/v1/account/identities").header("Authorization", auth)).andExpect(jsonPath("$.values.length()").value(1))
    }

    @Test
    fun `an account without an email re-authenticates with an app id token of its own provider account - another account's token does not count`() {
        val auth = bearer(social("c-noemail-nat").andExpect(status().isOk).andReturn())
        social("c-third").andExpect(status().isOk)
        deleteWith(auth, """{"provider":"fakeidp","idToken":"t-third"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_FAILED"))
        deleteWith(auth, """{"provider":"fakeidp","idToken":"forged"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ACCOUNT.REAUTH_FAILED"))
        deleteWith(auth, """{"provider":"fakeidp","authorizationCode":"c-noemail-nat","idToken":"t-noemail-nat"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        deleteWith(auth, """{"provider":"fakeidp"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        deleteWith(auth, """{"provider":"fakeidp","idToken":"t-noemail-nat"}""").andExpect(status().isAccepted).andExpect(jsonPath("$.value.status").value("DELETION_SCHEDULED"))
    }
}
