package dev.sumin.skeleton.inquiry.jdbc

import dev.sumin.skeleton.inquiry.InquiryAdminReader
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import javax.sql.DataSource
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/**
 * 문의 읽기 포트만 — select 뿐이라 스키마(마이그레이션은 `inquiry-jdbc`)를 만들거나 바꾸지 않는다.
 * SqlDialect 는 빈 조건에 넣지 않는다(방언 자동설정보다 먼저 평가된다).
 */
@AutoConfiguration(afterName = ["org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"])
@ConditionalOnClass(NamedParameterJdbcTemplate::class, SqlDialect::class)
@ConditionalOnBean(DataSource::class)
class InquiryReadAutoConfiguration {
    /** 통합 어드민 같은 다른 프로세스가 앱 DB 를 읽을 때 쓴다 — 쓰기는 앱 api 를 거친다 */
    @Bean
    @ConditionalOnMissingBean(InquiryAdminReader::class)
    fun jdbcInquiryAdminReader(dataSource: DataSource, dialect: SqlDialect): InquiryAdminReader = JdbcInquiryAdminReader(NamedParameterJdbcTemplate(dataSource), dialect)
}
