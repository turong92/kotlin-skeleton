package dev.sumin.skeleton.userblock.jdbc

import dev.sumin.skeleton.common.author.AuthorAdoptionListener
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.userblock.UserBlockStore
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
 * 차단 저장([UserBlockStore])을 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.user-block.enabled=true` 일 때만 선다** - 꺼진 앱은 이 모듈이 없는 앱과 같다.
 * 스키마는 모듈 마이그레이션 `db/migration/<vendor>/V20261224191342__user_blocks.sql` 을 앱의 `spring.flyway.locations=classpath:db/migration/{vendor}` 가 고른다.
 * **이 클래스의 이름(`dev.sumin.skeleton.userblock.jdbc.UserBlockJdbcAutoConfiguration`)을 `user-block` 의 `UserBlockAutoConfiguration` 이 문자열로 가리킨다.**
 */
@AutoConfiguration(after = [DataSourceAutoConfiguration::class])
@ConditionalOnClass(NamedParameterJdbcTemplate::class)
@ConditionalOnBean(DataSource::class)
@ConditionalOnProperty(prefix = "skeleton.user-block", name = ["enabled"], havingValue = "true")
class UserBlockJdbcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(UserBlockStore::class)
    fun jdbcUserBlockStore(dataSource: DataSource, dialect: SqlDialect): UserBlockStore = JdbcUserBlockStore(NamedParameterJdbcTemplate(dataSource), dialect)

    @Bean
    @ConditionalOnMissingBean(name = ["userBlockAuthorAdoptionListener"])   // 고리는 모듈마다 하나씩 있어 타입이 아니라 이름으로 비킨다
    fun userBlockAuthorAdoptionListener(dataSource: DataSource): AuthorAdoptionListener = JdbcUserBlockAuthorAdoption(NamedParameterJdbcTemplate(dataSource))
}
