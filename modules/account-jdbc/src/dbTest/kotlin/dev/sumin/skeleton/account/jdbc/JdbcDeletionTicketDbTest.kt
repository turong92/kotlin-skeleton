package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.account.Account
import dev.sumin.skeleton.account.AccountCore
import dev.sumin.skeleton.account.AccountException
import dev.sumin.skeleton.account.AccountProperties
import dev.sumin.skeleton.account.AccountStatus
import dev.sumin.skeleton.account.AdminBootstrap
import dev.sumin.skeleton.account.DeletionService
import dev.sumin.skeleton.account.Identity
import dev.sumin.skeleton.account.ReauthInput
import dev.sumin.skeleton.account.SocialReauth
import dev.sumin.skeleton.account.SocialReauthVerifier
import dev.sumin.skeleton.account.abuse.AccountRateLimits
import dev.sumin.skeleton.account.abuse.AccountTaskRunner
import dev.sumin.skeleton.account.abuse.CaptchaGate
import dev.sumin.skeleton.account.challenge.Challenges
import dev.sumin.skeleton.account.challenge.CodeHasher
import dev.sumin.skeleton.account.events.DefaultAccountEventPublisher
import dev.sumin.skeleton.account.mail.AccountLinks
import dev.sumin.skeleton.account.token.OneTimeTokenStore
import dev.sumin.skeleton.account.token.OneTimeTokens
import dev.sumin.skeleton.account.token.TokenPurposes
import dev.sumin.skeleton.account.token.TokenRow
import dev.sumin.skeleton.auth.session.SessionRevoker
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.springframework.jdbc.datasource.DataSourceTransactionManager

/**
 * 삭제 표 — 진짜 DB 에서 「표 쓰기 · 계정 상태 바꾸기 · 세션 닫기」가 한 트랜잭션이다 (두 DB 에서 같게).
 * 확인(peek)과 쓰기(consume) 사이에 만료 · 재발급이 끼면 REAUTH_FAILED 이고 계정은 ACTIVE · 세션은 그대로다.
 * 쓴 뒤 계정 변경이 거절되면(마지막 관리자) 쓰기도 되돌려져 표가 살아 있다.
 */
class JdbcDeletionTicketDbTest {
    private class Clock(var at: Instant = Instant.parse("2026-11-20T00:00:00Z")) : TimeProvider { override fun now() = at }

    /** consume 바로 앞에 [beforeConsume] 을 끼운다 — 확인과 쓰기 사이의 경쟁을 억지로 만든다 */
    private class Interfering(private val real: OneTimeTokenStore) : OneTimeTokenStore by real {
        var beforeConsume: (() -> Unit)? = null
        override fun consume(hash: String, purpose: String, now: Instant): TokenRow? {
            beforeConsume?.also { beforeConsume = null }?.invoke()
            return real.consume(hash, purpose, now)
        }
    }

    private val time = Clock()
    private val store = Interfering(AccountDb.tokens)
    private val revoked = mutableListOf<String>()
    private val props = AccountProperties(mail = AccountProperties.Mail(linkBaseUrl = "https://app.example.com"), deletion = AccountProperties.Deletion(socialReauth = true))
    private val events = DefaultAccountEventPublisher({ time.now() }) { emptyList() }
    private val core = AccountCore(
        AccountDb.accounts, props, time, events, OneTimeTokens(store, time), { }, AccountLinks(props.mail), AccountTaskRunner.DIRECT,
        AccountRateLimits({ dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore() }, time), CaptchaGate(null, false),
        { object : SessionRevoker { override fun revokeAll(accountId: String, exceptSessionId: String?) { revoked += accountId } } },
        AdminBootstrap(props.bootstrap, "ADMIN", { AccountDb.accounts }, { events }, time),
        Challenges(AccountDb.challenges, CodeHasher(ByteArray(32) { 7 }), time),
        { SocialReauthVerifier { _, _ -> true } }, { null }, JdbcAccountTransaction(DataSourceTransactionManager(AccountDb.dataSource)),
    )
    private val deletion = DeletionService(core)
    private val proof = SocialReauth("google", "fresh-code")
    private val ses = "ses_1"

    @BeforeTest fun clean() = AccountDb.clean()

    private fun account() {
        val now = time.now()
        AccountDb.accounts.insert(Account("acc_1", "ann@example.com", true, AccountStatus.ACTIVE, setOf("USER"), "Ann", "ko", null, now, now), listOf(Identity("idn_g", "acc_1", "google", "g-1", true, createdAt = now)))
    }

    private fun status() = AccountDb.accounts.findById("acc_1")!!.status
    private fun refused(block: () -> Unit) = assertFailsWith<AccountException> { block() }.errorCode.code

    @Test
    fun `the normal path spends the ticket, schedules the deletion and closes every session together`() {
        account()
        val ticket = deletion.issueTicket("acc_1", proof, ses).ticket
        deletion.delete("acc_1", ReauthInput(deletionTicket = ticket), ses)
        assertEquals(AccountStatus.DELETED, status())
        assertEquals(listOf("acc_1"), revoked)
        assertNull(core.tokens.peek(TokenPurposes.DELETION_TICKET, ticket), "the ticket is spent")
    }

    @Test
    fun `a ticket closed by a re-issue between the check and the spend leaves the account active and the sessions open`() {
        account()
        val stale = deletion.issueTicket("acc_1", proof, ses).ticket
        store.beforeConsume = { AccountDb.tokens.invalidateOpen(TokenPurposes.DELETION_TICKET, "acc_1", time.now()) }
        assertEquals("ACCOUNT.REAUTH_FAILED", refused { deletion.delete("acc_1", ReauthInput(deletionTicket = stale), ses) })
        assertEquals(AccountStatus.ACTIVE, status())
        assertEquals(emptyList(), revoked)
    }

    @Test
    fun `a ticket that runs out between the check and the spend leaves the account active and the sessions open`() {
        account()
        val ticket = deletion.issueTicket("acc_1", proof, ses).ticket
        store.beforeConsume = {
            AccountDb.jdbc.update(
                "update account_tokens set expires_at = :at where purpose = :p",
                mapOf("at" to DbTestDatabase.dialect.instantParam(time.now().minusSeconds(1)), "p" to TokenPurposes.DELETION_TICKET),
            )
        }
        assertEquals("ACCOUNT.REAUTH_FAILED", refused { deletion.delete("acc_1", ReauthInput(deletionTicket = ticket), ses) })
        assertEquals(AccountStatus.ACTIVE, status())
        assertEquals(emptyList(), revoked)
    }

    @Test
    fun `when the account change is refused after the spend (last admin) the spend is rolled back and the ticket stays usable`() {
        account()
        val ticket = deletion.issueTicket("acc_1", proof, ses).ticket
        AccountDb.accounts.grantRole("acc_1", "ADMIN", time.now())   // became the only admin after the ticket was issued
        assertEquals("ACCOUNT.LAST_ADMIN", refused { deletion.delete("acc_1", ReauthInput(deletionTicket = ticket), ses) })
        assertEquals(AccountStatus.ACTIVE, status())
        assertEquals(emptyList(), revoked)
        assertNotNull(core.tokens.peek(TokenPurposes.DELETION_TICKET, ticket), "the ticket is alive again")
    }
}
