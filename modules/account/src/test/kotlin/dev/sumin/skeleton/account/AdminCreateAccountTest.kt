package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.events.AccountEventType
import dev.sumin.skeleton.common.ApplicationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 운영자가 만든 계정 — 가입 창구를 거치지 않는 확인된 비밀번호 계정 한 줄 (규칙 · 해시는 포트, 메커니즘만) */
class AdminCreateAccountTest {
    private val h = AccountHarness()
    private fun code(block: () -> Unit) = assertFailsWith<ApplicationException> { block() }.errorCode.code

    @Test
    fun `creates a verified ACTIVE account with the default roles, one password identity and one event`() {
        val created = h.admin.createAccount("acc_boss", "  New.User@Example.com ", "tangerine-42-moon")

        val stored = h.repo.findByEmail("new.user@example.com")!!
        assertEquals(created.id, stored.id)
        assertTrue(stored.emailVerified)
        assertEquals(AccountStatus.ACTIVE, stored.status)
        assertEquals(h.core.props.defaultRoles, stored.roles)
        val identity = assertNotNull(h.repo.findIdentity(SignInMethods.PASSWORD, "new.user@example.com"))
        assertEquals("fake:tangerine-42-moon", identity.secret)
        assertEquals(true, identity.verified)
        val event = h.events.all.single { it.type == AccountEventType.ACCOUNT_CREATED_BY_ADMIN }
        assertEquals(created.id, event.accountId)
        assertEquals(mapOf("by" to "acc_boss"), event.detail)
    }

    @Test
    fun `the creation is written to the operator audit log with the actor and the new account id only`() {
        val created = h.admin.createAccount("acc_boss", "new@example.com", "tangerine-42-moon")
        assertEquals(listOf(dev.sumin.skeleton.common.authz.OperatorAction("acc_boss", "account.account.created", "account", created.id)), h.audit.actions.toList())
    }

    @Test
    fun `a refused creation leaves no audit line`() {
        h.activeAccount("ann@example.com")
        code { h.admin.createAccount("acc_boss", "ann@example.com", "tangerine-42-moon") }
        assertTrue(h.audit.actions.isEmpty())
    }

    @Test
    fun `an existing address is 409 EMAIL_TAKEN and nothing is written`() {
        h.activeAccount("ann@example.com")
        assertEquals("ACCOUNT.EMAIL_TAKEN", code { h.admin.createAccount("acc_boss", "ANN@example.com", "tangerine-42-moon") })
        assertTrue(h.events.all.none { it.type == AccountEventType.ACCOUNT_CREATED_BY_ADMIN })
    }

    @Test
    fun `a blocked address is 409 EMAIL_TAKEN`() {
        val boss = h.activeAccount("boss@example.com")
        val ann = h.activeAccount("ann@example.com")
        h.admin.suspend(boss.id, ann.id, "fraud", setOf("*"))
        assertTrue(h.purge.eraseSuspended(boss.id, ann.id, "fraud", setOf("*")))
        assertEquals("ACCOUNT.EMAIL_TAKEN", code { h.admin.createAccount(boss.id, "ann@example.com", "tangerine-42-moon") })
    }

    @Test
    fun `a password the rules refuse is PasswordPolicyException and no account appears`() {
        val failure = assertFailsWith<PasswordPolicyException> { h.admin.createAccount("acc_boss", "new@example.com", "short") }
        assertEquals(listOf(PasswordViolation.TOO_SHORT), failure.violations)
        assertEquals(null, h.repo.findByEmail("new@example.com"))
    }

    @Test
    fun `an address of the wrong shape is a validation failure`() {
        assertEquals("COMMON.VALIDATION_FAILED", code { h.admin.createAccount("acc_boss", "not-an-email", "tangerine-42-moon") })
    }
}
