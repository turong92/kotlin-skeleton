package dev.sumin.skeleton.moderation

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class ModerationAutoConfigurationTest {
    private val runner = ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ModerationAutoConfiguration::class.java))

    @Test
    fun `is off by default`() {
        runner.run { assertThat(it).doesNotHaveBean(Moderation::class.java) }
    }

    @Test
    fun `enabled without a store stops startup and says what to add`() {
        runner.withPropertyValues("skeleton.moderation.enabled=true").run {
            assertNotNull(it.startupFailure)
            assertTrue(generateSequence(it.startupFailure) { e -> e.cause }.any { e -> e.message?.contains("moderation-jdbc") == true })
        }
    }

    @Test
    fun `a threshold below one is refused`() {
        runner.withPropertyValues("skeleton.moderation.enabled=true", "skeleton.moderation.auto-hide-threshold=0")
            .withBean(ModerationStore::class.java, { throw UnsupportedOperationException() })
            .withBean(ModerationTasks::class.java, { ModerationTasks { _, _ -> } })
            .run { assertNotNull(it.startupFailure) }
    }
}
