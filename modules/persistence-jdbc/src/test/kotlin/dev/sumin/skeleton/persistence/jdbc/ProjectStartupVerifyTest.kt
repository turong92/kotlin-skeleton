package dev.sumin.skeleton.persistence.jdbc

import com.zaxxer.hikari.HikariDataSource
import dev.sumin.skeleton.common.project.ProjectRegistry
import java.sql.ResultSet
import java.time.Instant
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource

/** 기동 때 프로젝트 DB 계정 검사는 프로젝트 풀로 연결한다 — 멈춘 DB 가 있으면 기동 실패. 끄면 풀은 처음 쓸 때 열린다(기동 때 연결 0). */
class ProjectStartupVerifyTest {
    @Configuration(proxyBeanMethods = false)
    class Config {
        @Bean fun registry(environment: Environment): ProjectRegistry = ProjectRegistry.from(environment)

        @Bean fun dialect(): SqlDialect = object : SqlDialect {
            override val vendor = "postgresql"
            override val schemaIsDatabase = false
            override fun instantParam(value: Instant?): Any? = value
            override fun readInstant(rs: ResultSet, column: String): Instant? = null
            override fun insertIgnore(table: String, columns: List<String>, conflictColumns: List<String>) = ""
        }
    }

    // 닫힌 포트의 DB — 프로젝트 풀이 열리면 실패한다
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ProjectDataSourceAutoConfiguration::class.java))
        .withUserConfiguration(Config::class.java)
        .withPropertyValues(
            "spring.datasource.url=jdbc:postgresql://localhost:1/none",
            "skeleton.projects.a.hosts=a.test",
            "skeleton.projects.a.schema=pa",
            "skeleton.projects.a.datasource.username=u",
            "skeleton.projects.a.datasource.password=p",
            "skeleton.projects.a.datasource.connect-timeout=500ms",
        )

    @Test
    fun `by default the start opens every project pool to check the accounts - a stopped database fails the start`() {
        runner.run { ctx -> assertThat(ctx).hasFailed() }
    }

    @Test
    fun `with the check off the start opens no connection and a pool opens on first use`() {
        runner.withPropertyValues("skeleton.project-accounts.verify-on-startup=false").run { ctx ->
            assertThat(ctx).hasNotFailed()
            assertThat(ctx).doesNotHaveBean(ProjectAccountsVerifier::class.java)
            val pool = (ctx.getBean(DataSource::class.java) as AbstractRoutingDataSource).resolvedDataSources.values.single() as HikariDataSource
            assertThat(pool.isRunning).isFalse()
        }
    }
}
