package dev.sumin.skeleton.follow

import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.follow.web.FollowController
import dev.sumin.skeleton.follow.web.FollowWebAutoConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner

/** 꺼짐이 기본 · 켰는데 빠진 것이 있으면 무엇이 문제인지 말하고 멈춘다 */
class FollowAutoConfigurationTest {
    private val bare = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(FollowAutoConfiguration::class.java, FollowWebAutoConfiguration::class.java))
    private val store = MemoryFollowStore()
    private val withStore = bare.withBean(FollowStore::class.java, { store })
    private val ready = withStore.withBean("targets", FollowTargetSource::class.java, { TestTargets() })
    private val on = arrayOf("skeleton.follow.enabled=true", "skeleton.follow.max-per-account=10")

    private fun failure(runner: WebApplicationContextRunner, vararg properties: String): String {
        var message = ""
        runner.withPropertyValues(*properties).run { ctx ->
            message = generateSequence(assertNotNull(ctx.startupFailure)) { it.cause }.joinToString("\n") { it.message.orEmpty() }
        }
        return message
    }

    @Test
    fun `off by default - no beans and no path`() {
        ready.run { ctx ->
            assertEquals(null, ctx.startupFailure)
            assertTrue(ctx.getBeansOfType(Follows::class.java).isEmpty())
            assertTrue(ctx.getBeansOfType(FollowController::class.java).isEmpty())
            assertTrue(ctx.getBeansOfType(AccountErasureListener::class.java).isEmpty())
        }
    }

    @Test
    fun `switched on it serves the path and erases a closed account`() {
        ready.withPropertyValues(*on).run { ctx ->
            assertNotNull(ctx.getBean(FollowController::class.java))
            store.insert(Follow("me", "author", "1", true, T0))
            store.insert(Follow("you", "author", "1", true, T0))
            ctx.getBean(AccountErasureListener::class.java).erase(ErasureRequest("me", "deleted:x"))
            assertEquals(listOf("you"), store.rows.values.map { it.accountId })
        }
    }

    @Test
    fun `startup names what is missing`() {
        val bareTargets = bare.withBean("targets", FollowTargetSource::class.java, { TestTargets() })
        assertTrue("follow-jdbc" in failure(bareTargets, *on))
        assertTrue("skeleton.follow.max-per-account" in failure(ready, on[0]))
        assertTrue("skeleton.follow.max-per-account" in failure(ready, on[0], "skeleton.follow.max-per-account=0"))
        assertTrue("skeleton.follow.rate-limit.capacity" in failure(ready, *on, "skeleton.follow.rate-limit.capacity=0"))
        assertTrue("skeleton.follow.rate-limit.window" in failure(ready, *on, "skeleton.follow.rate-limit.window=0s"))
        assertTrue("FollowTargetSource" in failure(withStore, *on))
    }

    @Test
    fun `two sources for one kind are named`() {
        val doubled = ready.withBean("more", FollowTargetSource::class.java, { TestTargets(setOf("topic", "author")) })
        val message = failure(doubled, *on)
        assertTrue("author" in message && "FollowTargetSource" in message && "TestTargets" in message, message)
        assertTrue("topic" !in message, message)
    }

    @Test
    fun `a kind that cannot be a path or a column value is named`() {
        listOf("Author", "au thor", "", "a".repeat(65)).forEach { kind ->
            val message = failure(withStore.withBean("targets", FollowTargetSource::class.java, { TestTargets(setOf("topic", kind)) }), *on)
            assertTrue("'$kind'" in message && "TestTargets" in message, message)
        }
    }
}
