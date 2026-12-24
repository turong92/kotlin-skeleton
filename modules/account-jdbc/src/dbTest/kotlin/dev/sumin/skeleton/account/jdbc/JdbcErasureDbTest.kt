package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.account.Account
import dev.sumin.skeleton.account.AccountBlocks
import dev.sumin.skeleton.account.AccountPatch
import dev.sumin.skeleton.account.AccountStatus
import dev.sumin.skeleton.account.AddIdentityResult
import dev.sumin.skeleton.account.ChangeEmailResult
import dev.sumin.skeleton.account.GuardedResult
import dev.sumin.skeleton.account.Identity
import dev.sumin.skeleton.account.challenge.ChallengePurposes
import dev.sumin.skeleton.account.challenge.ChallengeRow
import dev.sumin.skeleton.account.events.AccountEvent
import dev.sumin.skeleton.account.events.AccountEventType
import dev.sumin.skeleton.account.token.TokenPurposes
import dev.sumin.skeleton.account.token.TokenRow
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 두 DB 에서 — 지울 때 행은 남고 개인정보는 한 트랜잭션으로 사라지고, 이메일 유니크는 NULL 을 여럿 허용하고, 되살리기와 지우기 중 하나만 이긴다 */
class JdbcErasureDbTest {
    private val repo = AccountDb.accounts
    private val jdbc = AccountDb.jdbc
    private val now = Instant.parse("2026-10-06T00:00:00.123456Z")
    private val due = now.plus(Duration.ofDays(30))
    private val loginIdBlocks = AccountBlocks(AccountDb.blocks, "a-long-random-block-secret".toByteArray(), Duration.ZERO, TimeProvider.systemUtc())

    @BeforeTest fun clean() = AccountDb.clean()

    private fun leaving(id: String = "acc_1", email: String = "ann@example.com", purgeAfter: Instant = now.minusSeconds(60), loginId: String? = null) {
        assertTrue(
            repo.insert(
                Account(id, email, true, AccountStatus.DELETED, setOf("USER", "ADMIN"), "Ann Kim", "ko", "Asia/Seoul", now, now, lastLoginAt = now, suspendedReason = "spam", deletedAt = now.minusSeconds(3600), purgeAfter = purgeAfter, loginId = loginId),
                listOf(
                    Identity("idn_${id}_pw", id, "password", email, true, "{bcrypt}hash", null, now),
                    Identity("idn_${id}_g", id, "google", "google-subject-$id", true, null, null, now),
                ),
                loginId?.let { loginIdBlocks.loginIdHash(it) },
            ),
        )
    }

    private fun token(hash: String, purpose: String, subject: String, account: String?, payload: String? = null) =
        AccountDb.tokens.insert(TokenRow(hash, purpose, subject, account, payload, now, now.plusSeconds(600)))

    private fun challenge(id: String, purpose: String, subject: String, account: String?, payload: String? = null, ip: String? = null) =
        AccountDb.challenges.insert(ChallengeRow(id, purpose, subject, account, null, payload, null, "codehash", 5, 0, now, now.plusSeconds(600), now, ip))

    @Test
    fun `erasing keeps only the id, created_at and a terminal status and removes everything personal in one go`() {
        leaving()
        token("h1", TokenPurposes.PASSWORD_RESET, "ann@example.com", "acc_1")
        token("h2", TokenPurposes.MAGIC_LINK, "ann@example.com", null)
        token("h3", "email_change", "acc_1", "acc_1", payload = "new-address@example.com")
        challenge("c1", ChallengePurposes.EMAIL_CHANGE, "acc_1", "acc_1", payload = "new-address@example.com", ip = "203.0.113.77")
        challenge("c2", ChallengePurposes.SIGN_UP, "ann@example.com", null, ip = "203.0.113.77")
        AccountDb.audit.on(AccountEvent(AccountEventType.LOGIN_SUCCESS, "acc_1", now, "203.0.113.77", mapOf("method" to "google")))
        AccountDb.audit.on(AccountEvent(AccountEventType.LOGIN_SUCCESS, "acc_other", now, "198.51.100.9", mapOf("method" to "password")))

        assertTrue(repo.erase("acc_1", now))

        val kept = assertNotNull(repo.findById("acc_1"))
        assertEquals(AccountStatus.ERASED, kept.status)
        assertNull(kept.email); assertNull(kept.displayName); assertNull(kept.locale); assertNull(kept.timeZone); assertNull(kept.suspendedReason); assertNull(kept.lastLoginAt); assertNull(kept.purgeAfter)
        assertEquals(now, kept.erasedAt)
        assertEquals(now, kept.createdAt)
        assertFalse(kept.emailVerified)
        assertTrue(kept.roles.isEmpty())
        assertTrue(repo.identitiesOf("acc_1").isEmpty())
        assertEquals(0, jdbc.queryForObject("select count(*) from account_tokens", emptyMap<String, Any>(), Int::class.java))
        assertEquals(0, jdbc.queryForObject("select count(*) from account_challenges", emptyMap<String, Any>(), Int::class.java))
        // 감사: 사건 줄은 남고 IP · 상세만 비운다 — 다른 계정의 줄은 건드리지 않는다
        val mine = jdbc.queryForList("select ip, detail from account_audit where account_id = 'acc_1'", emptyMap<String, Any>())
        assertEquals(1, mine.size)
        assertNull(mine.single()["ip"]); assertNull(mine.single()["detail"])
        assertEquals("198.51.100.9", jdbc.queryForObject("select ip from account_audit where account_id = 'acc_other'", emptyMap<String, Any>(), String::class.java))
    }

    /** 심은 값마다 지우기 전에 스캔이 **적어도 한 곳**에서 찾아야 한다 — 하나라도 못 찾으면 그 값의 "사라졌다" 는 아무것도 증명하지 못한다 */
    private fun assertEveryValueIsSeen(planted: List<String>) {
        planted.forEach { value ->
            assertTrue(PlantedDataScan.find(jdbc, DbTestDatabase.vendor, listOf(value)).isNotEmpty(), "the scan must see '$value' before the erasure, or its absence afterwards proves nothing")
        }
    }

    private fun plantEverythingPersonal() {
        leaving(loginId = "ann.login")   // 로그인 아이디 — 다른 곳에서 쓰는 핸들과 같을 수 있는 개인정보. 해시 표에는 해시만 남는다
        repo.update("acc_1", dev.sumin.skeleton.account.AccountPatch(contactEmail = "reach.me@example.com"), now)   // 연락 이메일 — 계정 이메일과 별개의 개인정보
        token("h1", TokenPurposes.PASSWORD_RESET, "ann@example.com", "acc_1")
        token("h2", TokenPurposes.MAGIC_LINK, "ann@example.com", null)
        // 이메일을 바꾸기 전 옛 주소로 걸린 토큰 — 주인은 계정 id 다
        token("h3", TokenPurposes.PASSWORD_RESET, "ann.old@example.com", "acc_1")
        challenge("c1", ChallengePurposes.EMAIL_CHANGE, "acc_1", "acc_1", payload = "new-address@example.com", ip = "203.0.113.77")
        challenge("c2", ChallengePurposes.SIGN_UP, "ann@example.com", null, ip = "203.0.113.77")
        AccountDb.audit.on(AccountEvent(AccountEventType.LOGIN_SUCCESS, "acc_1", now, "203.0.113.77", mapOf("method" to "google")))
    }

    private val plantedValues = listOf("ann@example.com", "Ann Kim", "google-subject-acc_1", "203.0.113.77", "{bcrypt}hash", "ann.old@example.com", "new-address@example.com", "reach.me@example.com", "ann.login")

    @Test
    fun `after erasure no column of any table still holds the email, name, provider subject, IP or other planted personal values`() {
        plantEverythingPersonal()
        assertEveryValueIsSeen(plantedValues)

        assertTrue(repo.erase("acc_1", now))

        assertEquals(emptyList(), PlantedDataScan.find(jdbc, DbTestDatabase.vendor, plantedValues))
    }

    @Test
    fun `the DELETE mode purge leaves the same nothing behind - tokens, codes and the audit IP and detail go with the row`() {
        plantEverythingPersonal()
        assertEveryValueIsSeen(plantedValues)

        assertTrue(repo.purge("acc_1", now))

        assertNull(repo.findById("acc_1"))
        assertEquals(emptyList(), PlantedDataScan.find(jdbc, DbTestDatabase.vendor, plantedValues))
        val audit = jdbc.queryForList("select ip, detail from account_audit where account_id = 'acc_1'", emptyMap<String, Any>())
        assertEquals(1, audit.size, "the event line stays (kind, time, account id)")
        assertNull(audit.single()["ip"]); assertNull(audit.single()["detail"])
    }

    @Test
    fun `a forced purge of a suspended account scrubs the same way, and a purge needs its condition`() {
        plantEverythingPersonal()
        jdbc.update("update accounts set status = 'SUSPENDED', deleted_at = null, purge_after = null where id = 'acc_1'", emptyMap<String, Any>())
        assertFalse(repo.purge("acc_1", now), "not forced, not deleted: untouched")
        assertEquals("ann@example.com", repo.findById("acc_1")!!.email)
        assertEquals(3, jdbc.queryForObject("select count(*) from account_tokens", emptyMap<String, Any>(), Int::class.java))

        assertTrue(repo.purge("acc_1", now, forced = true))
        assertEquals(emptyList(), PlantedDataScan.find(jdbc, DbTestDatabase.vendor, plantedValues))
    }

    @Test
    fun `audit lines that name no account cannot be attributed to the person and stay - the boundary of the erasure`() {
        leaving()
        AccountDb.audit.on(AccountEvent(AccountEventType.LOGIN_FAILURE, null, now, "198.51.100.200", emptyMap()))
        assertTrue(repo.erase("acc_1", now))
        assertEquals("198.51.100.200", jdbc.queryForObject("select ip from account_audit where account_id is null", emptyMap<String, Any>(), String::class.java))
    }

    @Test
    fun `the unique email key allows any number of erased accounts, and the freed address can be registered again as a new account`() {
        repeat(3) { leaving("acc_$it", "u$it@example.com") }
        repeat(3) { assertTrue(repo.erase("acc_$it", now)) }
        assertEquals(3, jdbc.queryForObject("select count(*) from accounts where email is null", emptyMap<String, Any>(), Int::class.java))
        val fresh = Account("acc_new", "u0@example.com", true, AccountStatus.ACTIVE, setOf("USER"), null, null, null, now, now)
        assertTrue(repo.insert(fresh, listOf(Identity("idn_new", "acc_new", "password", "u0@example.com", true, "{bcrypt}x", null, now))))
        assertEquals("acc_new", repo.findByEmail("u0@example.com")!!.id)
        assertEquals(AccountStatus.ERASED, repo.findById("acc_0")!!.status)
    }

    @Test
    fun `erasing needs a deleted account whose grace is over - a restored, still-waiting or already erased account is left alone`() {
        leaving("acc_wait", "w@example.com", purgeAfter = due)
        assertFalse(repo.erase("acc_wait", now), "grace not over")
        assertEquals("w@example.com", repo.findById("acc_wait")!!.email)

        leaving("acc_back", "b@example.com", purgeAfter = now.plusSeconds(1))
        assertTrue(repo.restore("acc_back", AccountStatus.ACTIVE, now))
        assertFalse(repo.erase("acc_back", now.plusSeconds(10)), "restored")
        assertEquals("b@example.com", repo.findById("acc_back")!!.email)

        leaving("acc_done", "d@example.com")
        assertTrue(repo.erase("acc_done", now))
        assertFalse(repo.erase("acc_done", now), "second time: nothing to do")
        assertFalse(repo.erase("acc_missing", now))
    }

    @Test
    fun `an erased account can no longer be restored or given a role`() {
        leaving()
        assertTrue(repo.erase("acc_1", now))
        assertFalse(repo.restore("acc_1", AccountStatus.ACTIVE, now.minusSeconds(3600)))
        assertFalse(repo.grantRole("acc_1", "ADMIN", now))
        assertTrue(repo.findById("acc_1")!!.roles.isEmpty())
    }

    @Test
    fun `nothing is written to an erased row - profile, status, email and sign-in methods are refused by the repository`() {
        leaving()
        assertTrue(repo.erase("acc_1", now))
        assertNull(repo.update("acc_1", AccountPatch(locale = "en", timeZone = "UTC", status = AccountStatus.ACTIVE), now.plusSeconds(5)))
        assertEquals(GuardedResult.NOT_FOUND, repo.updateUnlessLast("acc_1", AccountPatch(status = AccountStatus.ACTIVE, clearSuspendedReason = true), now.plusSeconds(5), "ADMIN"))
        assertEquals(ChangeEmailResult.NOT_FOUND, repo.changeEmail("acc_1", "mallory@example.com", now.plusSeconds(5)))
        assertFalse(repo.addIdentity(Identity("idn_late", "acc_1", "google", "late-subject", true, null, null, now)))
        assertEquals(AddIdentityResult.STALE, repo.addIdentityIfEmailVerified(Identity("idn_late2", "acc_1", "google", "late-subject-2", true, null, null, now), expectEmailVerified = false))
        val row = repo.findById("acc_1")!!
        assertEquals(AccountStatus.ERASED, row.status)
        assertNull(row.email); assertNull(row.displayName); assertNull(row.locale); assertNull(row.timeZone)
        assertEquals(now, row.updatedAt)
        assertTrue(repo.identitiesOf("acc_1").isEmpty())
    }

    @Test
    fun `claiming the erasure needs the same condition as erasing, can be repeated, and freezes the status against restore and status updates`() {
        leaving("acc_wait", "w@example.com", purgeAfter = due)
        assertFalse(repo.claimErasure("acc_wait", now), "grace not over")
        assertFalse(repo.claimErasure("acc_missing", now))

        leaving("acc_1", "c@example.com", purgeAfter = now.plusSeconds(1))
        assertTrue(repo.claimErasure("acc_1", now.plusSeconds(5)))
        assertTrue(repo.claimErasure("acc_1", now.plusSeconds(6)), "a retry after a failed listener claims again")
        assertFalse(repo.restore("acc_1", AccountStatus.ACTIVE, now), "a clock that still sees the grace running cannot win any more")
        assertNull(repo.update("acc_1", AccountPatch(status = AccountStatus.ACTIVE), now))
        assertEquals(GuardedResult.NOT_FOUND, repo.updateUnlessLast("acc_1", AccountPatch(status = AccountStatus.SUSPENDED), now, "ADMIN"))
        assertEquals("ko", repo.update("acc_1", AccountPatch(locale = "ko"), now)!!.locale, "plain profile writes are not a status change")
        assertEquals(AccountStatus.DELETED, repo.findById("acc_1")!!.status)

        assertTrue(repo.erase("acc_1", now.plusSeconds(10)))
        assertEquals(AccountStatus.ERASED, repo.findById("acc_1")!!.status)
        assertEquals(0, jdbc.queryForObject("select count(*) from accounts where erase_claimed_at is not null", emptyMap<String, Any>(), Int::class.java), "the claim mark goes with the erasure")
    }

    @Test
    fun `an administrator's forced claim needs a suspended account and stops an unsuspend`() {
        leaving("acc_1", "c@example.com")
        jdbc.update("update accounts set status = 'SUSPENDED', deleted_at = null, purge_after = null where id = 'acc_1'", emptyMap<String, Any>())
        assertFalse(repo.claimErasure("acc_1", now), "not forced: only a deleted account past its grace")
        assertTrue(repo.claimErasure("acc_1", now, forced = true))
        assertNull(repo.update("acc_1", AccountPatch(status = AccountStatus.ACTIVE, clearSuspendedReason = true), now))
        assertEquals(AccountStatus.SUSPENDED, repo.findById("acc_1")!!.status)
    }

    @Test
    fun `releasing a claim lets the status change again - and an erased row has nothing to release`() {
        leaving("acc_1", "c@example.com")
        jdbc.update("update accounts set status = 'SUSPENDED', deleted_at = null, purge_after = null where id = 'acc_1'", emptyMap<String, Any>())
        assertFalse(repo.releaseErasureClaim("acc_1"), "nothing was claimed")
        assertTrue(repo.claimErasure("acc_1", now, forced = true))
        assertTrue(repo.releaseErasureClaim("acc_1"))
        assertFalse(repo.releaseErasureClaim("acc_1"), "already released")
        assertEquals(AccountStatus.ACTIVE, repo.update("acc_1", AccountPatch(status = AccountStatus.ACTIVE, clearSuspendedReason = true), now)!!.status)
    }

    @Test
    fun `a claim racing a restore that reads a slower clock has exactly one winner, and the loser leaves no trace`() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(20) { round ->
                val id = "acc_claim_$round"
                leaving(id, "claim$round@example.com", purgeAfter = now.plusSeconds(1))
                val go = CountDownLatch(1)
                val restoreWon = AtomicInteger(); val claimWon = AtomicInteger()
                val jobs = (1..4).map { pool.submit { go.await(); if (repo.restore(id, AccountStatus.ACTIVE, now)) restoreWon.incrementAndGet() } } +
                    (1..4).map { pool.submit { go.await(); if (repo.claimErasure(id, now.plusSeconds(5))) claimWon.incrementAndGet() } }
                go.countDown(); jobs.forEach { it.get() }
                // 선점은 되살리기가 이기기 전에만 성공한다 · 되살리기는 선점 전에만 — 둘 중 하나, 그리고 그 하나가 끝까지 간다
                assertTrue(restoreWon.get() == 1 && claimWon.get() == 0 || restoreWon.get() == 0 && claimWon.get() == 4, "round $round: restore=${restoreWon.get()} claim=${claimWon.get()}")
                val status = repo.findById(id)!!.status
                assertEquals(if (restoreWon.get() == 1) AccountStatus.ACTIVE else AccountStatus.DELETED, status)
            }
        } finally { pool.shutdown() }
    }

    @Test
    fun `the admin search leaves erased accounts out unless the status is asked for`() {
        leaving("acc_gone", "gone@example.com"); repo.erase("acc_gone", now)
        assertTrue(repo.insert(Account("acc_live", "live@example.com", true, AccountStatus.ACTIVE, setOf("USER"), null, null, null, now, now), emptyList()))
        assertEquals(listOf("acc_live"), repo.search(null, null, 0, 10).items.map { it.id })
        assertEquals(listOf("acc_gone"), repo.search(null, AccountStatus.ERASED, 0, 10).items.map { it.id })
    }

    @Test
    fun `a restore racing the erasure at the end of the grace has exactly one winner`() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(20) { round ->
                val id = "acc_race_$round"
                leaving(id, "race$round@example.com", purgeAfter = now.plusSeconds(1))
                val go = CountDownLatch(1)
                val restoreWon = AtomicInteger(); val eraseWon = AtomicInteger()
                // 되살리는 쪽은 유예가 끝나기 전의 시각, 지우는 쪽은 끝난 뒤의 시각을 본다 (인스턴스 사이 시계 차이)
                val jobs = (1..4).map { pool.submit { go.await(); if (repo.restore(id, AccountStatus.ACTIVE, now)) restoreWon.incrementAndGet() } } +
                    (1..4).map { pool.submit { go.await(); if (repo.erase(id, now.plusSeconds(5))) eraseWon.incrementAndGet() } }
                go.countDown(); jobs.forEach { it.get() }
                assertEquals(1, restoreWon.get() + eraseWon.get(), "round $round: restore=${restoreWon.get()} erase=${eraseWon.get()}")
                val status = repo.findById(id)!!.status
                assertEquals(if (restoreWon.get() == 1) AccountStatus.ACTIVE else AccountStatus.ERASED, status)
                if (status == AccountStatus.ACTIVE) assertEquals("race$round@example.com", repo.findById(id)!!.email)
            }
        } finally { pool.shutdown() }
    }
}
