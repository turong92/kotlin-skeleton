package dev.sumin.skeleton.follow.jdbc

import dev.sumin.skeleton.follow.FollowStore
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import javax.sql.DataSource
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/**
 * 팔로우 저장([FollowStore])을 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.follow.enabled=true` 일 때만 선다** - 꺼진 앱은 이 모듈이 없는 앱과 같다.
 * 스키마는 모듈 마이그레이션 `db/migration/<vendor>/V20261229150200__follows.sql` 을 앱의 `spring.flyway.locations=classpath:db/migration/{vendor}` 가 고른다.
 * **이 클래스의 이름(`dev.sumin.skeleton.follow.jdbc.FollowJdbcAutoConfiguration`)을 `follow` 의 `FollowAutoConfiguration` 이 문자열로 가리킨다.**
 */
@AutoConfiguration(after = [DataSourceAutoConfiguration::class])
@ConditionalOnClass(NamedParameterJdbcTemplate::class)
@ConditionalOnBean(DataSource::class)
@ConditionalOnProperty(prefix = "skeleton.follow", name = ["enabled"], havingValue = "true")
class FollowJdbcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(FollowStore::class)
    fun jdbcFollowStore(dataSource: DataSource, dialect: SqlDialect): FollowStore = JdbcFollowStore(NamedParameterJdbcTemplate(dataSource), dialect)
}
