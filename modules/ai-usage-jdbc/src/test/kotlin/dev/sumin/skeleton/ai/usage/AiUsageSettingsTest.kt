package dev.sumin.skeleton.ai.usage

import dev.sumin.skeleton.ai.AiAutoConfiguration
import dev.sumin.skeleton.ai.AiClient
import dev.sumin.skeleton.ai.AiFailureKind
import dev.sumin.skeleton.ai.AiRequest
import dev.sumin.skeleton.ai.AiResult
import kotlin.test.Test
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.beans.factory.support.StaticListableBeanFactory
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.junit.jupiter.api.extension.ExtendWith

/** 잘못 적은 한도가 «한도 없음»으로 뜨지 않는가 */
@ExtendWith(OutputCaptureExtension::class)
class AiUsageSettingsTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AiAutoConfiguration::class.java, AiUsageJdbcAutoConfiguration::class.java))

    @Test
    fun `a wrong limit stops the start and names the setting`() {
        val wrong = mapOf(
            listOf("skeleton.ai-usage.daily-calls=-1") to "daily-calls",
            listOf("skeleton.ai-usage.purposes[0].name=reply", "skeleton.ai-usage.purposes[0].daily-tokens=-1") to "reply",
            listOf("skeleton.ai-usage.purposes[0].name=Reply", "skeleton.ai-usage.purposes[0].daily-calls=1") to "Reply",
            listOf("skeleton.ai-usage.purposes[0].name=reply", "skeleton.ai-usage.purposes[0].daily-call=1") to "neither",
            listOf("skeleton.ai-usage.purposes[0].name=reply", "skeleton.ai-usage.purposes[0].daily-calls=1", "skeleton.ai-usage.purposes[1].name=reply", "skeleton.ai-usage.purposes[1].daily-calls=1") to "more than once",
        )
        for ((properties, named) in wrong) {
            runner.withPropertyValues(*properties.toTypedArray()).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("skeleton.ai-usage").hasMessageContaining(named)
            }
        }
    }

    @Test
    fun `an app that replaces AiClient is told that its limits do not apply`(output: CapturedOutput) {
        val own = object : AiClient {
            override fun available(purpose: String) = true
            override fun answer(request: AiRequest): AiResult = AiResult.Failure(AiFailureKind.DISABLED)
        }
        val clients = StaticListableBeanFactory(mapOf("own" to own)).getBeanProvider(AiClient::class.java)
        AiUsageJdbcAutoConfiguration().aiUsageLimitCheck(AiUsageProperties(), clients).afterSingletonsInstantiated()
        assertThat(output).doesNotContain("brings its own AiClient")
        AiUsageJdbcAutoConfiguration().aiUsageLimitCheck(AiUsageProperties(dailyCalls = 1), clients).afterSingletonsInstantiated()
        assertThat(output).contains("brings its own AiClient")
    }

    @Test
    fun `without a database the app does not start unlimited`() {
        runner.withPropertyValues("skeleton.ai-usage.daily-calls=1").run { context -> assertThat(context).hasFailed() }
    }
}
