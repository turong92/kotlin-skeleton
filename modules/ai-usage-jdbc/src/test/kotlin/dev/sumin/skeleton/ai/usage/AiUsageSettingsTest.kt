package dev.sumin.skeleton.ai.usage

import dev.sumin.skeleton.ai.AiAutoConfiguration
import kotlin.test.Test
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/** 잘못 적은 한도가 «한도 없음»으로 뜨지 않는가 */
class AiUsageSettingsTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AiAutoConfiguration::class.java, AiUsageJdbcAutoConfiguration::class.java))

    @Test
    fun `a wrong limit stops the start and names the setting`() {
        val wrong = mapOf(
            listOf("skeleton.ai-usage.daily-calls=-1") to "daily-calls",
            listOf("skeleton.ai-usage.purposes[0].name=reply", "skeleton.ai-usage.purposes[0].daily-tokens=-1") to "reply",
            listOf("skeleton.ai-usage.purposes[0].name=Reply") to "Reply",
            listOf("skeleton.ai-usage.purposes[0].name=reply", "skeleton.ai-usage.purposes[1].name=reply") to "more than once",
        )
        for ((properties, named) in wrong) {
            runner.withPropertyValues(*properties.toTypedArray()).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai-usage").hasMessageContaining(named)
            }
        }
    }

    @Test
    fun `without a database the app does not start unlimited`() {
        runner.withPropertyValues("skeleton.ai-usage.daily-calls=1").run { context -> assertThat(context).hasFailed() }
    }
}
