package dev.sumin.skeleton.account

import dev.sumin.skeleton.common.project.ProjectAutoConfiguration
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class AccountBlocksProjectKeyTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ProjectAutoConfiguration::class.java, AccountAutoConfiguration::class.java))
        .withPropertyValues("skeleton.account.password.bcrypt-strength=4", "skeleton.account.blocks.secret=common-secret")

    private fun projects(vararg extra: String) = arrayOf(
        "skeleton.projects.a.schema=pa", "skeleton.projects.a.hosts[0]=a.test",
        "skeleton.projects.b.schema=pb", "skeleton.projects.b.hosts[0]=b.test",
        *extra,
    )

    private fun account(email: String) = Account("acc-1", email, true, AccountStatus.ACTIVE, setOf("USER"), null, null, null, java.time.Instant.EPOCH, java.time.Instant.EPOCH)

    @Test
    fun `a block row written under project A key is matched in A and not in B`() {
        runner.withPropertyValues(*projects("skeleton.projects.a.config.account.blocks.secret=secret-a", "skeleton.projects.b.config.account.blocks.secret=secret-b")).run { ctx ->
            assertNull(ctx.startupFailure)
            val blocks = ctx.getBean(AccountBlocks::class.java)
            val registry = ctx.getBean(ProjectRegistry::class.java)
            val a = registry.byId("a")!!
            val b = registry.byId("b")!!
            ProjectContext.runIn(a) { blocks.add(account("gone@example.com"), emptyList(), null, null) }
            assertTrue(ProjectContext.runIn(a) { blocks.blocked("gone@example.com") })
            assertFalse(ProjectContext.runIn(b) { blocks.blocked("gone@example.com") })
            // 문맥이 없으면 공통 키 - A 의 행은 맞지 않는다
            assertFalse(blocks.blocked("gone@example.com"))
        }
    }

    @Test
    fun `a row written by the app under its own secret is matched by the same project in the shared tool`() {
        val appSecret = "app-a-secret"
        val fromApp = AccountBlocks(InMemoryAccountBlockStore(), appSecret.toByteArray(), java.time.Duration.ZERO, MutableTime())
        runner.withPropertyValues(*projects("skeleton.projects.a.config.account.blocks.secret=$appSecret")).run { ctx ->
            val blocks = ctx.getBean(AccountBlocks::class.java)
            val a = ctx.getBean(ProjectRegistry::class.java).byId("a")!!
            assertEquals(fromApp.emailHash("x@example.com"), ProjectContext.runIn(a) { blocks.emailHash("x@example.com") })
        }
    }

    @Test
    fun `a project that does not write a key falls back to the common key - same as no project context`() {
        runner.withPropertyValues(*projects("skeleton.projects.a.config.account.blocks.secret=secret-a")).run { ctx ->
            val blocks = ctx.getBean(AccountBlocks::class.java)
            val registry = ctx.getBean(ProjectRegistry::class.java)
            val inB = ProjectContext.runIn(registry.byId("b")!!) { blocks.emailHash("x@example.com") }
            assertEquals(blocks.emailHash("x@example.com"), inB)
            assertNotEquals(blocks.emailHash("x@example.com"), ProjectContext.runIn(registry.byId("a")!!) { blocks.emailHash("x@example.com") })
        }
    }

    @Test
    fun `the project secret never shows in toString of the blocks or the properties`() {
        runner.withPropertyValues(*projects("skeleton.projects.a.config.account.blocks.secret=secret-a-visible")).run { ctx ->
            assertFalse("secret-a-visible" in ctx.getBean(AccountBlocks::class.java).toString())
        }
    }
}
