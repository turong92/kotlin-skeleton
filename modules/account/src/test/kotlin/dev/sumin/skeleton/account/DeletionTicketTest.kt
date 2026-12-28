package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.mail.MailKind
import dev.sumin.skeleton.account.social.AccountSocialReauthVerifier
import dev.sumin.skeleton.auth.social.config.AuthSocialProperties
import dev.sumin.skeleton.auth.social.oauth.OAuthInvalidAuthorizationCodeException
import dev.sumin.skeleton.auth.social.oauth.OAuthProvider
import dev.sumin.skeleton.auth.social.oauth.OAuthProviderRegistry
import dev.sumin.skeleton.auth.social.oauth.OAuthUserProfile
import dev.sumin.skeleton.common.ApplicationException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 삭제 앞의 소셜 재인증 — 주소가 있는 계정도 메일 코드 대신 새 소셜 코드로 지울 수 있고([Reauth.check] `socialInsteadOfCode`, 삭제 길만),
 * 소셜 증명을 **먼저** 확인해 5분짜리 1회용 삭제 표([DeletionService.issueTicket])를 받아 둔 뒤 그 표로 지울 수도 있다
 */
class DeletionTicketTest {
    /** 인가 코드는 한 번만 통한다. `good-<계정>[:n]` 은 그 계정에 연결된 제공자 계정(`naver-<계정>`)의 것 */
    private class OneShotProvider(override val providerId: String) : OAuthProvider {
        private val spent = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        override fun fetchProfile(authorizationCode: String, redirectUri: String?): OAuthUserProfile {
            if (!authorizationCode.startsWith("good-") || !spent.add(authorizationCode)) throw OAuthInvalidAuthorizationCodeException(providerId)
            return OAuthUserProfile(providerId, "naver-" + authorizationCode.removePrefix("good-").substringBefore(':'), null, null, null)
        }
    }

    private lateinit var verifier: SocialReauthVerifier
    /** `deletion.social-reauth=true` — 이 시험들이 보는 길은 켠 앱에만 있다(기본은 꺼짐, 맨 아래 시험) */
    private val h = AccountHarness(
        props = AccountProperties(
            mail = AccountProperties.Mail(linkBaseUrl = "https://app.example.com"),
            password = AccountProperties.Password(bcryptStrength = 4),
            deletion = AccountProperties.Deletion(socialReauth = true),
        ),
        socialReauth = SocialReauthVerifier { accountId, proof -> verifier.verify(accountId, proof) },
    )
    init {
        val naver = OneShotProvider("naver")
        verifier = AccountSocialReauthVerifier(OAuthProviderRegistry(listOf(naver), AuthSocialProperties(providers = mapOf("naver" to AuthSocialProperties.Provider(enabled = true)))), h.core)
    }
    private val ses = "ses_1"
    private fun social(code: String = "good-acc_s") = SocialReauth("naver", code, "https://app/cb")
    private fun code(block: () -> Unit) = assertFailsWith<ApplicationException> { block() }.errorCode.code

    /** 비밀번호 없이 주소가 있고 naver 가 연결된 계정 */
    private fun withAddress(id: String = "acc_s", roles: Set<String> = setOf("USER")): Account {
        val now = h.time.now()
        val account = Account(id, "$id@example.com", true, AccountStatus.ACTIVE, roles, null, null, null, now, now)
        h.repo.insert(account, listOf(Identity("idn_$id", id, "naver", "naver-$id", true, createdAt = now)))
        return account
    }

    @Test
    fun `an account with an address deletes itself with a fresh social code instead of the mailed code`() {
        withAddress()
        h.deletion.delete("acc_s", ReauthInput(social = social()), ses)
        assertEquals(AccountStatus.DELETED, h.repo.findById("acc_s")!!.status)
        assertEquals(0, h.mailer.of(MailKind.DELETE_CODE).size)
    }

    @Test
    fun `the social proof instead of the code is for deletion only - changing the email still wants the mailed code`() {
        withAddress()
        assertEquals("ACCOUNT.REAUTH_REQUIRED", code { h.emailChange.request("acc_s", "new@example.com", ReauthInput(social = social()), ses) })
        assertEquals(0, h.mailer.of(MailKind.EMAIL_CHANGE_CODE).size)
    }

    @Test
    fun `a password account still deletes with its password - a social code does not stand in for it`() {
        val a = h.activeAccount()
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete(a.id, ReauthInput(social = social()), ses) })
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.issueTicket(a.id, social(), ses) }, "no ticket for a password account (400)")
        assertEquals(AccountStatus.ACTIVE, h.repo.findById(a.id)!!.status)
    }

    @Test
    fun `a ticket is issued after the social proof, deletes nothing by itself, and is spent by one delete`() {
        withAddress()
        val ticket = h.deletion.issueTicket("acc_s", social(), ses)
        assertEquals(h.time.now().plus(Duration.ofMinutes(5)), ticket.expiresAt)
        assertFalse(ticket.ticket in ticket.toString(), "the raw ticket stays out of logs")
        assertEquals(AccountStatus.ACTIVE, h.repo.findById("acc_s")!!.status)
        assertEquals(emptyList(), h.revoker.calls)

        h.deletion.delete("acc_s", ReauthInput(deletionTicket = ticket.ticket), ses)
        assertEquals(AccountStatus.DELETED, h.repo.findById("acc_s")!!.status)
        assertTrue(h.revoker.calls.any { it == ("acc_s" to null) })
        assertFalse(h.tokens.hasOpen(dev.sumin.skeleton.account.token.TokenPurposes.DELETION_TICKET, "acc_s"), "spent")
    }

    @Test
    fun `issuing a ticket refuses a wrong or replayed social code`() {
        withAddress()
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.issueTicket("acc_s", social("bad"), ses) })
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.issueTicket("acc_s", social("good-someone"), ses) })
        h.deletion.issueTicket("acc_s", social("good-acc_s:1"), ses)
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.issueTicket("acc_s", social("good-acc_s:1"), ses) })
    }

    @Test
    fun `a ticket is refused when expired, forged, of another account or of another session - and nothing changes`() {
        withAddress("acc_s")
        withAddress("acc_t")
        val ticket = h.deletion.issueTicket("acc_s", social(), ses).ticket
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete("acc_s", ReauthInput(deletionTicket = "forged-ticket-0123456789abc"), ses) })
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete("acc_t", ReauthInput(deletionTicket = ticket), ses) })
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete("acc_s", ReauthInput(deletionTicket = ticket), "ses_other") })
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete("acc_s", ReauthInput(deletionTicket = ticket), null) })
        h.time.advance(Duration.ofMinutes(5).plusSeconds(1))
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete("acc_s", ReauthInput(deletionTicket = ticket), ses) })
        assertEquals(AccountStatus.ACTIVE, h.repo.findById("acc_s")!!.status)
        assertEquals(AccountStatus.ACTIVE, h.repo.findById("acc_t")!!.status)
        assertEquals(emptyList(), h.revoker.calls)
    }

    @Test
    fun `a ticket goes first - a wrong ticket is not rescued by another proof sent with it`() {
        withAddress()
        assertEquals("ACCOUNT.REAUTH_FAILED", code { h.deletion.delete("acc_s", ReauthInput(social = social(), deletionTicket = "forged-ticket-0123456789abc"), ses) })
        assertEquals(AccountStatus.ACTIVE, h.repo.findById("acc_s")!!.status)
    }

    @Test
    fun `a suspended account and the last administrator get no ticket, and the social code is not spent on them`() {
        withAddress("acc_s")
        h.repo.update("acc_s", AccountPatch(status = AccountStatus.SUSPENDED), h.time.now())
        assertEquals("ACCOUNT.SUSPENDED_CANNOT_DELETE", code { h.deletion.issueTicket("acc_s", social(), ses) })
        withAddress("acc_admin", setOf("USER", h.superRole))
        assertEquals("ACCOUNT.LAST_ADMIN", code { h.deletion.issueTicket("acc_admin", social("good-acc_admin"), ses) })
        assertFalse(h.tokens.hasOpen(dev.sumin.skeleton.account.token.TokenPurposes.DELETION_TICKET, "acc_admin"))
        // the codes were never sent to the provider, so they still prove the accounts once nothing stands in the way
        h.repo.update("acc_s", AccountPatch(status = AccountStatus.ACTIVE), h.time.now())
        h.deletion.issueTicket("acc_s", social(), ses)
        withAddress("acc_admin2", setOf("USER", h.superRole))
        h.deletion.issueTicket("acc_admin", social("good-acc_admin"), ses)
    }

    @Test
    fun `a ticket is refused for an account a deletion check blocks`() {
        val blocked = AccountHarness(
            props = AccountProperties(mail = AccountProperties.Mail(linkBaseUrl = "https://app.example.com"), deletion = AccountProperties.Deletion(socialReauth = true)),
            socialReauth = SocialReauthVerifier { _, _ -> true },
            deletionChecks = listOf(dev.sumin.skeleton.common.account.AccountDeletionCheck { listOf(dev.sumin.skeleton.common.account.DeletionBlocker("billing", "UNSETTLED")) }),
        )
        val now = blocked.time.now()
        blocked.repo.insert(Account("acc_b", "b@example.com", true, AccountStatus.ACTIVE, setOf("USER"), null, null, null, now, now), emptyList())
        assertEquals("ACCOUNT.DELETION_BLOCKED", assertFailsWith<ApplicationException> { blocked.deletion.issueTicket("acc_b", social(), ses) }.errorCode.code)
    }

    @Test
    fun `a ticket is no proof for other re-authentications`() {
        withAddress()
        val ticket = h.deletion.issueTicket("acc_s", social(), ses).ticket
        assertEquals("ACCOUNT.REAUTH_REQUIRED", code { h.emailChange.request("acc_s", "new@example.com", ReauthInput(deletionTicket = ticket), ses) })
    }

    @Test
    fun `by default (social-reauth off) an account with an address still needs the mailed code and gets no ticket`() {
        val off = AccountHarness(socialReauth = SocialReauthVerifier { _, _ -> true })
        val now = off.time.now()
        off.repo.insert(Account("acc_o", "o@example.com", true, AccountStatus.ACTIVE, setOf("USER"), null, null, null, now, now), emptyList())
        assertEquals("ACCOUNT.REAUTH_REQUIRED", assertFailsWith<ApplicationException> { off.deletion.delete("acc_o", ReauthInput(social = social()), ses) }.errorCode.code)
        assertEquals("COMMON.NOT_FOUND", assertFailsWith<ApplicationException> { off.deletion.issueTicket("acc_o", social(), ses) }.errorCode.code)
        assertEquals(AccountStatus.ACTIVE, off.repo.findById("acc_o")!!.status)
    }
}
