package dev.sumin.skeleton.persistence.jdbc

import dev.sumin.skeleton.common.project.Project
import dev.sumin.skeleton.common.project.ProjectDatasource
import java.sql.Connection
import java.sql.DriverManager
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails

class ProjectAccountsVerifierTest {
    private val details = object : JdbcConnectionDetails {
        override fun getUsername() = "common"
        override fun getPassword() = "pw"
        override fun getJdbcUrl() = "jdbc:postgresql://one/app"
    }

    private fun project(id: String, url: String? = null, user: String? = null) =
        Project(id, emptyList(), id, ProjectDatasource(username = user, url = url), emptyMap())

    private fun verify(vararg projects: Project) =
        ProjectAccountsVerifier(projects.toList(), details, "mysql") { DriverManager.getConnection("jdbc:h2:mem:verifier;DB_CLOSE_DELAY=-1") as Connection }.afterSingletonsInstantiated()

    @Test
    fun `the same account on the same database server fails - the same account name on two servers is two accounts`() {
        assertThatThrownBy { verify(project("a", user = "u"), project("b", user = "u")) }.hasMessageContaining("'a', 'b'").hasMessageContaining("same database account")
        assertThatThrownBy { verify(project("a"), project("b", url = "jdbc:postgresql://one/app")) }.hasMessageContaining("same database account")   // 공통 서버와 같은 url
        assertThatCode { verify(project("a", url = "jdbc:postgresql://one/app", user = "u"), project("b", url = "jdbc:postgresql://two/app", user = "u")) }.doesNotThrowAnyException()
    }
}
