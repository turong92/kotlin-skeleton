package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.wake.JobWake
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import javax.sql.DataSource
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * `skeleton.job-queue.enabled=false` 로 끈다. 스키마는 모듈 마이그레이션 `db/migration/<vendor>/V20260910010000__jobs.sql`
 * 을 앱의 `spring.flyway.locations=classpath:db/migration/{vendor}` 가 고른다. Flyway 를 안 쓰는 앱은 그 SQL 을 `schema.sql` 에 복사한다.
 */
@AutoConfiguration(after = [JdbcClientAutoConfiguration::class, DataSourceTransactionManagerAutoConfiguration::class])
@ConditionalOnBean(DataSource::class, JdbcClient::class)
@ConditionalOnProperty(prefix = "skeleton.job-queue", name = ["enabled"], havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(JobQueueProperties::class)
class JobQueueJdbcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun jdbcJobRepository(jdbc: JdbcClient, transactionManager: PlatformTransactionManager, dialect: SqlDialect) =
        JdbcJobRepository(jdbc, TransactionTemplate(transactionManager), dialect)

    /** 관리 화면용 읽기 전용 조회 — 통합 어드민이 앱 DB 를 직접 읽을 때 쓴다 */
    @Bean
    @ConditionalOnMissingBean
    fun jdbcJobAdminReader(jdbc: JdbcClient, dialect: SqlDialect) = JdbcJobAdminReader(jdbc, dialect)

    /** DEAD 잡 다시 시도 — 앱 api 가 서비스 자격으로 부른다. 성공하면 일꾼을 깨워 바로 집게 한다 */
    @Bean
    @ConditionalOnMissingBean
    fun jobAdminService(
        repository: JdbcJobRepository,
        timeProvider: ObjectProvider<TimeProvider>,
        worker: ObjectProvider<JobQueueWorker>,
        jobWake: ObjectProvider<JobWake>,
    ) = JobAdminService(repository, timeProvider.getIfAvailable { TimeProvider.systemUtc() }, onRetried = { worker.getIfAvailable()?.wake() }, jobWake = jobWake.getIfAvailable())

    @Bean
    @ConditionalOnMissingBean
    fun jobContextPropagator(properties: JobQueueProperties): JobContextPropagator = MdcJobContextPropagator(properties.propagatedMdcKeys)

    @Bean
    @ConditionalOnMissingBean
    fun jobLanes(): JobLanes = JobLanes.NONE

    @Bean
    @ConditionalOnMissingBean(JobQueue::class)
    fun jdbcJobQueue(
        repository: JdbcJobRepository,
        properties: JobQueueProperties,
        timeProvider: ObjectProvider<TimeProvider>,
        propagator: JobContextPropagator,
        worker: ObjectProvider<JobQueueWorker>,
        lanes: JobLanes,
        jobWake: ObjectProvider<JobWake>,
    ): JobQueue = JdbcJobQueue(
        repository, properties, timeProvider.getIfAvailable { TimeProvider.systemUtc() }, propagator,
        onCommitted = { worker.getIfAvailable()?.wake() }, lanes = lanes, jobWake = jobWake.getIfAvailable(), // 일꾼은 처리기(큐를 부를 수 있는 빈)를 모으므로 늦게 찾는다 — 빈 순환을 피한다
    )

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "skeleton.job-queue.retention", name = ["enabled"], havingValue = "true")
    fun jobRetention(repository: JdbcJobRepository, properties: JobQueueProperties, timeProvider: ObjectProvider<TimeProvider>) =
        JobRetention(repository, properties.retention, timeProvider.getIfAvailable { TimeProvider.systemUtc() })

    @Bean // SmartLifecycle - 시작 · 종료는 스프링이 단계로 부른다 (JobQueueWorker.stop 참고)
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "skeleton.job-queue", name = ["worker-enabled"], havingValue = "true", matchIfMissing = true)
    fun jobQueueWorker(
        repository: JdbcJobRepository,
        handlers: ObjectProvider<JobHandler>,
        properties: JobQueueProperties,
        timeProvider: ObjectProvider<TimeProvider>,
        propagator: JobContextPropagator,
        deadListeners: ObjectProvider<JobDeadListener>,
        retention: ObjectProvider<JobRetention>,
        projects: ObjectProvider<ProjectRegistry>,
        lanes: JobLanes,
        jobWake: ObjectProvider<JobWake>,
    ) = JobQueueWorker(
        repository, handlers.orderedStream().toList(), properties, timeProvider.getIfAvailable { TimeProvider.systemUtc() },
        propagator, deadListeners.orderedStream().toList(), retention.getIfAvailable(), projects.getIfAvailable(), lanes, jobWake.getIfAvailable(),
    )
}
