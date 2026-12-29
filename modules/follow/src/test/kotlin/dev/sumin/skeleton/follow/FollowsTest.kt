package dev.sumin.skeleton.follow

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 앱 코드가 부르는 쪽 */
class FollowsTest {
    private val store = MemoryFollowStore()

    private fun follows(store: FollowStore = this.store) =
        Follows(store, FollowTargets(listOf(TestTargets())), InMemoryFixedWindowRateLimitStore(), TimeProvider { T0 }, FollowProperties(maxPerAccount = 10))

    @Test
    fun `every asked id has an answer`() {
        val follows = follows()
        follows.follow("a", "author", "1", alert = false)
        follows.follow("b", "author", "1")
        assertEquals(mapOf("1" to FollowState(true, false, T0), "2" to FollowState.NONE), follows.state("a", "author", listOf("1", "2")))
        assertEquals(mapOf("1" to 2L, "2" to 0L), follows.counts("author", listOf("1", "2")))
        assertEquals(2L, follows.count("author", "1"))
        assertEquals(listOf("b"), follows.alertAudience("author", "1", null, 10))
        assertFailsWith<IllegalArgumentException> { follows.alertAudience("author", "1", null, 0) }
    }

    /** 찾아본 뒤 같은 사람의 다른 요청이 먼저 넣었다 - 진 쪽이 분명히 말한 알림 값은 남는다 */
    @Test
    fun `losing a race keeps the alert that was asked for`() {
        val racing = object : FollowStore by store {
            override fun insert(follow: Follow) {
                store.insert(follow.copy(alert = true, createdAt = T0.minusSeconds(1)))
                store.insert(follow)
            }
        }
        assertEquals(FollowState(true, false, T0.minusSeconds(1)), follows(racing).follow("a", "author", "1", alert = false))
        assertEquals(false, store.rows.values.single().alert)
    }

    /** 마지막 한 자리를 두 번 눌렀다 - 진 쪽도 상한 오류가 아니라 팔로우한 상태를 받는다 */
    @Test
    fun `losing a race for the last place answers the follow`() {
        val racing = object : FollowStore by store {
            override fun countOf(accountId: String): Long {
                store.insert(Follow(accountId, "author", "1", true, T0))
                return 10
            }
        }
        assertEquals(FollowState(true, false, T0), follows(racing).follow("a", "author", "1", alert = false))
        assertEquals(false, store.rows.values.single().alert)
        assertFailsWith<ApplicationException> { follows(racing).follow("a", "author", "2") }
    }

    /** 없는 종류는 조용히 "0명"이 되지 않는다 - 앱 코드의 오타다 */
    @Test
    fun `app code hears about a kind nobody handles`() {
        val follows = follows()
        listOf<() -> Any?>(
            { follows.state("a", "planet", listOf("1")) },
            { follows.count("planet", "1") },
            { follows.counts("planet", listOf("1")) },
            { follows.alertAudience("planet", "1", null, 10) },
            { follows.removeTarget("planet", "1") },
        ).forEach { call -> assertTrue("planet" in assertFailsWith<IllegalArgumentException> { call() }.message.orEmpty()) }
    }
}
