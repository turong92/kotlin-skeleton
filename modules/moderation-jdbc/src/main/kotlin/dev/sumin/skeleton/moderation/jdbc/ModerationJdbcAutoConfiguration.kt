package dev.sumin.skeleton.moderation.jdbc

import dev.sumin.skeleton.jobqueue.jdbc.JobQueue
import dev.sumin.skeleton.jobqueue.jdbc.JobQueueJdbcAutoConfiguration
import dev.sumin.skeleton.json.JsonAutoConfiguration
import dev.sumin.skeleton.json.JsonCodec
import dev.sumin.skeleton.moderation.ModerationStore
import dev.sumin.skeleton.moderation.ModerationTasks
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import javax.sql.DataSource
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 저장([ModerationStore])을 JDBC(PostgreSQL · MySQL)로, 상태 변경 일([ModerationTasks])을 `job-queue-jdbc` 로 구현한다.
 * **`skeleton.moderation.enabled=true` 일 때만 선다** - 꺼진 앱은 이 모듈이 없는 앱과 같다. 큐가 꺼져 있으면(`skeleton.job-queue.enabled=false`) 시작이 실패하고 `JobQueue` 빈이 없다고 말한다.
 * 스키마는 모듈 마이그레이션 `db/migration/<vendor>/V20261204010000__moderation.sql` 을 앱의 `spring.flyway.locations=classpath:db/migration/{vendor}` 가 고른다.
 * **이 클래스의 이름(`dev.sumin.skeleton.moderation.jdbc.ModerationJdbcAutoConfiguration`)을 `moderation` 의 `ModerationAutoConfiguration` 이 문자열로 가리킨다.**
 */
@AutoConfiguration(
    after = [DataSourceAutoConfiguration::class, DataSourceTransactionManagerAutoConfiguration::class, JobQueueJdbcAutoConfiguration::class, JsonAutoConfiguration::class],
)
@ConditionalOnClass(NamedParameterJdbcTemplate::class)
@ConditionalOnBean(DataSource::class)
@ConditionalOnProperty(prefix = "skeleton.moderation", name = ["enabled"], havingValue = "true")
class ModerationJdbcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(ModerationStore::class)
    fun jdbcModerationStore(dataSource: DataSource, transactionManager: PlatformTransactionManager, dialect: SqlDialect): ModerationStore =
        JdbcModerationStore(NamedParameterJdbcTemplate(dataSource), TransactionTemplate(transactionManager), dialect)

    @Bean
    @ConditionalOnMissingBean(ModerationTasks::class)
    fun jdbcModerationTasks(queue: JobQueue, json: JsonCodec): ModerationTasks = JdbcModerationTasks(queue, json)
}
