package dev.sumin.skeleton.persistence.jdbc

import com.zaxxer.hikari.HikariDataSource
import dev.sumin.skeleton.common.project.Project
import dev.sumin.skeleton.common.project.ProjectDatasource
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.health.contributor.HealthContributor
import org.springframework.boot.jdbc.autoconfigure.health.DataSourceHealthContributorAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** `/health` 가 프로젝트 풀을 보게 할지는 Boot 표준 키 `management.health.db.enabled` 하나로 정한다 (기본은 본다). `ignore-routing-data-sources` 는 DataSource 가 라우팅 하나뿐이면 기여자를 못 만들어 기동이 실패하므로 쓰지 않는다. */
class ProjectHealthTest {
    @Configuration(proxyBeanMethods = false)
    class Config {
        @Bean
        fun dataSource(): DataSource = ProjectRoutingDataSource(listOf(Project("a", emptyList(), "a", ProjectDatasource(), emptyMap()))) {
            HikariDataSource().apply { jdbcUrl = "jdbc:postgresql://localhost:1/none" }   // 닫힌 포트 — 쓰면 실패한다
        }.also { it.afterPropertiesSet() }
    }

    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DataSourceHealthContributorAutoConfiguration::class.java))
        .withUserConfiguration(Config::class.java)

    @Test
    fun `by default the db health looks at every project pool - the key turns that off so a stopped project cannot fail the probe`() {
        runner.run { ctx -> assertThat(ctx.getBeansOfType(HealthContributor::class.java)).containsKey("dbHealthContributor") }
        runner.withPropertyValues("management.health.db.enabled=false")
            .run { ctx -> assertThat(ctx.getBeansOfType(HealthContributor::class.java)).doesNotContainKey("dbHealthContributor") }
    }
}
