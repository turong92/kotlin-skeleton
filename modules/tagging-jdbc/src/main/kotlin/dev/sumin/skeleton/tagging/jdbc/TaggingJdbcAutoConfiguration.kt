package dev.sumin.skeleton.tagging.jdbc

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.tagging.TagStore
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
 * 태그 저장([TagStore])을 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.tagging.enabled=true` 일 때만 선다** - 꺼진 앱은 이 모듈이 없는 앱과 같다.
 * 스키마는 모듈 마이그레이션 `db/migration/<vendor>/V20261229150100__content_tags.sql` 을 앱의 `spring.flyway.locations=classpath:db/migration/{vendor}` 가 고른다.
 * **이 클래스의 이름(`dev.sumin.skeleton.tagging.jdbc.TaggingJdbcAutoConfiguration`)을 `tagging` 의 `TaggingAutoConfiguration` 이 문자열로 가리킨다.**
 */
@AutoConfiguration(after = [DataSourceAutoConfiguration::class, DataSourceTransactionManagerAutoConfiguration::class])
@ConditionalOnClass(NamedParameterJdbcTemplate::class)
@ConditionalOnBean(DataSource::class)
@ConditionalOnProperty(prefix = "skeleton.tagging", name = ["enabled"], havingValue = "true")
class TaggingJdbcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(TagStore::class)
    fun jdbcTagStore(dataSource: DataSource, transactionManager: PlatformTransactionManager, dialect: SqlDialect): TagStore =
        JdbcTagStore(NamedParameterJdbcTemplate(dataSource), TransactionTemplate(transactionManager), dialect)
}
