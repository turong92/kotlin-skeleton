package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.account.Account
import dev.sumin.skeleton.account.AccountStatus
import dev.sumin.skeleton.account.SignupSource
import dev.sumin.skeleton.account.SignupSourceListener
import dev.sumin.skeleton.account.events.AccountEvent
import dev.sumin.skeleton.account.events.AccountEventType
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 두 DB 에서 — 가입 출처: 비밀번호 · 소셜 가입 모두 한 줄, 같은 계정은 처음 값 유지, 계정을 지우면(ERASED) 줄도 없다 */
class JdbcSignupSourceDbTest {
    private val at = Instant.parse("2026-12-29T00:00:00.123456Z")
    private val store = JdbcSignupSourceStore(AccountDb.jdbc, DbTestDatabase.dialect)
    private val erasure = SignupSourceErasureListener(AccountDb.jdbc)

    @BeforeTest fun clean() = AccountDb.clean()   // 출처 줄은 계정 줄과 함께 지워진다(on delete cascade)

    private fun account(id: String) =
        assertTrue(AccountDb.accounts.insert(Account(id, "$id@example.com", true, AccountStatus.ACTIVE, setOf("USER"), null, null, null, at, at), emptyList()))

    private fun signUp(id: String, method: String) = AccountEvent(AccountEventType.SIGN_UP, id, at, null, mapOf("method" to method))

    @Test
    fun `a password sign-up and a social sign-up each leave one row with every column`() {
        account("pw"); account("so")
        val listener = SignupSourceListener(store) { "v=1&utm_source=newsletter&utm_medium=email&utm_campaign=spring&ref=www.news.example.com" }
        listener.on(signUp("pw", "password"))
        SignupSourceListener(store) { "v=1" }.on(signUp("so", "google"))

        assertEquals(SignupSource("newsletter", "email", "spring", "news.example.com"), store.find("pw"))
        assertEquals(SignupSource(SignupSource.DIRECT, null, null, null), store.find("so"))
        assertEquals(at, AccountDb.jdbc.query("select created_at from account_signup_sources where account_id = 'pw'", emptyMap<String, Any>()) { rs, _ -> DbTestDatabase.dialect.readInstant(rs, "created_at") }.single())
    }

    @Test
    fun `the same account twice keeps the first value`() {
        account("a1")
        assertTrue(store.saveIfAbsent("a1", SignupSource("ads", "cpc", null, null), at))
        assertFalse(store.saveIfAbsent("a1", SignupSource("later", null, null, null), at.plusSeconds(5)))
        assertEquals(SignupSource("ads", "cpc", null, null), store.find("a1"))
    }

    @Test
    fun `erasing the account removes its row and leaves others, and running it twice is fine`() {
        account("gone"); account("kept")
        store.saveIfAbsent("gone", SignupSource("ads", null, null, null), at)
        store.saveIfAbsent("kept", SignupSource("ads", null, null, null), at)
        // 지우기(ERASED)는 계정 줄을 남긴다 — cascade 가 아니라 이 고리가 지운다(AccountPurgeService 가 계정을 지우기 전에 부른다)
        erasure.erase(ErasureRequest("gone", "deleted:x"))
        erasure.erase(ErasureRequest("gone", "deleted:x"))
        assertNull(store.find("gone"))
        assertEquals("ads", store.find("kept")?.source)
    }

    @Test
    fun `the flow segments map each cohort account to its source and leave out accounts without a row`() {
        account("s1"); account("s2"); account("s3"); account("outside")
        store.saveIfAbsent("s1", SignupSource("newsletter", "email", null, null), at)
        store.saveIfAbsent("s2", SignupSource(SignupSource.DIRECT, null, null, null), at)
        store.saveIfAbsent("outside", SignupSource("ads", null, null, null), at)   // 묶음 밖
        val cohort = listOf("s1", "s2", "s3").map { dev.sumin.skeleton.common.dashboard.DashboardCohortMember(it, at) }

        assertEquals(mapOf("s1" to "newsletter", "s2" to SignupSource.DIRECT), AccountSignupSegments(AccountDb.jdbc).segmentOf(cohort))
    }
}
