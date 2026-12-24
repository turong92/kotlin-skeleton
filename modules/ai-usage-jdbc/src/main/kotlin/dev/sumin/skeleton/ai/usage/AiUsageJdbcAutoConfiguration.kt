package dev.sumin.skeleton.ai.usage

import dev.sumin.skeleton.ai.AiClient
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.time.DateTimeException
import java.time.ZoneId
import org.slf4j.LoggerFactory
import org.springframework.aop.support.AopUtils
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager

/**
 * AI 사용량 저장과 하루 한도(PostgreSQL · MySQL). 스키마는 모듈 마이그레이션 `db/migration/<vendor>/V20261224213837__ai_usage.sql`.
 *
 * **조건을 달지 않는다** — DB 가 없다고 조용히 비키면 한도를 적은 앱이 한도 없이 돈을 쓴다. DB 가 없으면 기동이 실패한다.
 * 앱이 `AiCallGate` 를 하나 더 내도 비키지 않고 기동이 실패한다(문은 하나) — 이 문을 감싸려면 앱의 것을 `@Primary` 로.
 */
@AutoConfiguration
@EnableConfigurationProperties(AiUsageProperties::class)
class AiUsageJdbcAutoConfiguration {
    @Bean
    fun jdbcAiUsage(
        properties: AiUsageProperties,
        environment: Environment,
        jdbc: JdbcClient,
        transactions: PlatformTransactionManager,
        dialect: SqlDialect,
        time: TimeProvider,
    ): JdbcAiUsage = JdbcAiUsage(jdbc, transactions, dialect, properties, zone(properties.zone, environment.getProperty("skeleton.time.default-zone")), time)

    /** 적용된 한도를 눈에 보이게 하고, 한도가 걸리지 않는 구성을 알린다 */
    @Bean
    fun aiUsageLimitCheck(properties: AiUsageProperties, clients: ObjectProvider<AiClient>) = SmartInitializingSingleton {
        if (!properties.limited) {
            log.info("AI daily limits: none")   // 설정 이름을 잘못 적으면 여기로 온다
            return@SmartInitializingSingleton
        }
        log.info("AI daily limits: calls={}, tokens={}, purposes={}", properties.dailyCalls, properties.dailyTokens, properties.purposes)
        if (properties.dailyCalls == null) {
            log.warn("skeleton.ai-usage.daily-calls is not set: calls that end without a token count (timeouts) and unlisted purposes are not limited by number.")
        }
        // 문과 훅은 `ai` 모듈의 기본 구현이 부른다. 앱이 낸 것은 스스로 부르지 않으면 한도가 없는 것과 같다
        clients.orderedStream().map { AopUtils.getTargetClass(it) }.filter { it.packageName != AiClient::class.java.packageName }.forEach {
            log.warn("The app brings its own AiClient {}: the daily limits apply only if it asks AiCallGate before sending and tells AiUsageListener after. To change keys or models, bring an AiProvider instead.", it.name)
        }
    }

    private fun zone(configured: String, appDefault: String?): ZoneId {
        val name = configured.ifBlank { appDefault.orEmpty().ifBlank { "Asia/Seoul" } }
        return try {
            ZoneId.of(name)
        } catch (e: DateTimeException) {
            throw IllegalStateException("Invalid time zone '$name' for skeleton.ai-usage.zone / skeleton.time.default-zone", e)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(AiUsageJdbcAutoConfiguration::class.java)
    }
}
