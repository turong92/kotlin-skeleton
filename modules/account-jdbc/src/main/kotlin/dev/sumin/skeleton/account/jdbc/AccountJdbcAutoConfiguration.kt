package dev.sumin.skeleton.account.jdbc

import dev.sumin.skeleton.account.AccountAutoConfiguration
import dev.sumin.skeleton.account.AccountBlockStore
import dev.sumin.skeleton.account.AccountMaintenanceLease
import dev.sumin.skeleton.account.SignupSourceStore
import dev.sumin.skeleton.account.TestAccountMarks
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.account.TestAccountFilter
import dev.sumin.skeleton.common.audience.AudienceSource
import dev.sumin.skeleton.common.time.TimeProvider
import org.springframework.beans.factory.ObjectProvider
import dev.sumin.skeleton.account.AccountRepository
import dev.sumin.skeleton.account.AccountTransaction
import dev.sumin.skeleton.account.challenge.ChallengeStore
import dev.sumin.skeleton.account.events.AccountEventListener
import dev.sumin.skeleton.account.token.OneTimeTokenStore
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
 * 계정 저장소 · 토큰 저장소를 JDBC(PostgreSQL · MySQL)로, 그리고 (켜면) 감사 기록을. 스키마는 모듈 마이그레이션
 * `db/migration/<vendor>/V20261005223426__accounts.sql` 을 앱의 `spring.flyway.locations=classpath:db/migration/{vendor}` 가 고른다.
 * [AccountAutoConfiguration] 보다 먼저 평가해 메모리 기본이 물러난다. 감사는 `skeleton.account.audit.enabled=true` 일 때만 쓴다.
 */
@AutoConfiguration(
    after = [DataSourceAutoConfiguration::class, DataSourceTransactionManagerAutoConfiguration::class],
    before = [AccountAutoConfiguration::class],
)
@ConditionalOnClass(NamedParameterJdbcTemplate::class)
@ConditionalOnBean(DataSource::class)
class AccountJdbcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(AccountRepository::class)
    fun jdbcAccountRepository(dataSource: DataSource, transactionManager: PlatformTransactionManager, dialect: SqlDialect): AccountRepository =
        JdbcAccountRepository(NamedParameterJdbcTemplate(dataSource), TransactionTemplate(transactionManager), dialect)

    /** 계정 만들기와 같이 가야 하는 쓰기(약관 동의 기록)를 한 DB 트랜잭션으로 묶는다 — 저장소들의 `TransactionTemplate` 이 이 트랜잭션에 합류한다 */
    @Bean
    @ConditionalOnMissingBean(AccountTransaction::class)
    fun jdbcAccountTransaction(transactionManager: PlatformTransactionManager): AccountTransaction = JdbcAccountTransaction(transactionManager)

    @Bean
    @ConditionalOnMissingBean(OneTimeTokenStore::class)
    fun jdbcOneTimeTokenStore(dataSource: DataSource, dialect: SqlDialect): OneTimeTokenStore = JdbcOneTimeTokenStore(NamedParameterJdbcTemplate(dataSource), dialect)

    @Bean
    @ConditionalOnMissingBean(ChallengeStore::class)
    fun jdbcChallengeStore(dataSource: DataSource, dialect: SqlDialect): ChallengeStore = JdbcChallengeStore(NamedParameterJdbcTemplate(dataSource), dialect)

    /** 여러 인스턴스 중 하나만 주기 정리를 하게 하는 DB 임대 — 인스턴스마다 잡이 쌓이지 않는다 */
    @Bean
    @ConditionalOnMissingBean(AccountMaintenanceLease::class)
    fun jdbcAccountMaintenanceLease(dataSource: DataSource, dialect: SqlDialect, time: ObjectProvider<TimeProvider>): AccountMaintenanceLease =
        JdbcAccountMaintenanceLease(NamedParameterJdbcTemplate(dataSource), dialect, time.getIfAvailable { TimeProvider.systemUtc() })

    @Bean
    @ConditionalOnMissingBean(AccountBlockStore::class)
    fun jdbcAccountBlockStore(dataSource: DataSource, dialect: SqlDialect): AccountBlockStore = JdbcAccountBlockStore(NamedParameterJdbcTemplate(dataSource), dialect)

    @Bean
    @ConditionalOnMissingBean(name = ["jdbcAccountAuditListener"])
    @ConditionalOnProperty(prefix = "skeleton.account.audit", name = ["enabled"], havingValue = "true")
    fun jdbcAccountAuditListener(dataSource: DataSource, dialect: SqlDialect): AccountEventListener = JdbcAccountAuditListener(NamedParameterJdbcTemplate(dataSource), dialect)

    /** 운영자의 시험 계정 표시 저장소 */
    @Bean
    @ConditionalOnMissingBean(TestAccountMarks::class)
    fun jdbcTestAccountMarks(dataSource: DataSource, dialect: SqlDialect): TestAccountMarks = JdbcTestAccountMarks(NamedParameterJdbcTemplate(dataSource), dialect)

    /** 가입 출처 저장소 — 듣는 쪽은 `skeleton.account.signup-source.enabled=true` 일 때만 `account` 가 등록한다(꺼져 있으면 이 빈을 아무도 쓰지 않는다) */
    @Bean
    @ConditionalOnMissingBean(SignupSourceStore::class)
    fun jdbcSignupSourceStore(dataSource: DataSource, dialect: SqlDialect): SignupSourceStore = JdbcSignupSourceStore(NamedParameterJdbcTemplate(dataSource), dialect)

    /** 계정을 지울 때 가입 출처 줄도 — 스위치와 상관없이(켰다가 끈 앱의 남은 줄) */
    @Bean
    @ConditionalOnMissingBean(name = ["signupSourceErasureListener"])
    fun signupSourceErasureListener(dataSource: DataSource): AccountErasureListener = SignupSourceErasureListener(NamedParameterJdbcTemplate(dataSource))

    /** 집계가 시험 계정을 빼는 조건 — 결제 · 쿠폰 · 활동 같은 모듈이 이 빈 하나만 보고 자기 질의에 붙인다 */
    @Bean
    @ConditionalOnMissingBean(TestAccountFilter::class)
    fun jdbcTestAccountFilter(): TestAccountFilter = JdbcTestAccountFilter()

    /** 공지 대상 `all` · `role` — 공지 모듈이 없으면 아무도 읽지 않는 빈이다 (읽을 때만 DB 를 부른다). `all` 은 시험 계정을 뺀다 */
    @Bean
    @ConditionalOnMissingBean(name = ["accountAllAudience"])
    fun accountAllAudience(dataSource: DataSource, filter: TestAccountFilter): AudienceSource = JdbcAccountAudiences.all(NamedParameterJdbcTemplate(dataSource), filter)

    @Bean
    @ConditionalOnMissingBean(name = ["accountRoleAudience"])
    fun accountRoleAudience(dataSource: DataSource): AudienceSource = JdbcAccountAudiences.role(NamedParameterJdbcTemplate(dataSource))
}
