package dev.sumin.skeleton.persistence.jdbc

import dev.sumin.skeleton.common.project.Project
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectDatasource
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.env.MockEnvironment
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/** 프로젝트마다 자기 DB 서버(컨테이너 둘)를 가지면, 한쪽 서버가 죽어도 다른 프로젝트의 요청은 성공한다. 컨테이너는 이 클래스에서 JVM 하나에 둘뿐. */
class ProjectOwnServersTest {
    private object Servers {
        val one: PostgreSQLContainer by lazy { start() }
        val two: PostgreSQLContainer by lazy { start() }
        private fun start() = PostgreSQLContainer(DockerImageName.parse("postgres:18")).also { it.start() }
    }

    private object Dialect : SqlDialect {
        override val vendor = "postgresql"
        override val schemaIsDatabase = false
        override fun instantParam(value: Instant?): Any? = value
        override fun readInstant(rs: ResultSet, column: String): Instant? = null
        override fun insertIgnore(table: String, columns: List<String>, conflictColumns: List<String>) = ""
    }

    private val common = object : JdbcConnectionDetails {
        override fun getUsername() = Servers.one.username
        override fun getPassword() = Servers.one.password
        override fun getJdbcUrl() = Servers.one.jdbcUrl
    }

    private fun project(id: String, server: PostgreSQLContainer, statementTimeout: Duration? = null) = Project(
        id, emptyList(), "public",
        ProjectDatasource(server.username, server.password, 2, server.jdbcUrl, Duration.ofSeconds(1), statementTimeout),
        emptyMap(),
    )

    private fun routing(vararg projects: Project) =
        ProjectRoutingDataSource(projects.toList()) { ProjectPools.create(it, common, Dialect, MockEnvironment()) }.also { it.afterPropertiesSet() }

    @Test
    fun `when one project's database server stops only that project's requests fail`() {
        val a = project("a", Servers.one)
        val b = project("b", Servers.two)
        val jdbc = JdbcTemplate(routing(a, b))
        assertThat(ProjectContext.runIn(a) { jdbc.queryForObject("select 1", Int::class.java) }).isEqualTo(1)
        assertThat(ProjectContext.runIn(b) { jdbc.queryForObject("select 1", Int::class.java) }).isEqualTo(1)

        Servers.two.stop()

        assertThatThrownBy { ProjectContext.runIn(b) { jdbc.queryForObject("select 1", Int::class.java) } }.isInstanceOf(Exception::class.java)
        assertThat(ProjectContext.runIn(a) { jdbc.queryForObject("select 1", Int::class.java) }).isEqualTo(1)
    }

    @Test
    fun `a project's statement timeout cuts a slow statement of that project only`() {
        val slow = project("slow", Servers.one, Duration.ofSeconds(1))
        val free = project("free", Servers.one)
        val jdbc = JdbcTemplate(routing(slow, free))
        assertThatThrownBy { ProjectContext.runIn(slow) { jdbc.queryForObject("select pg_sleep(3)::text", String::class.java) } }.isInstanceOf(org.springframework.dao.QueryTimeoutException::class.java)
        assertThat(ProjectContext.runIn(free) { jdbc.queryForObject("select pg_sleep(1.2)::text is not null", Boolean::class.java) }).isTrue()
    }
}
