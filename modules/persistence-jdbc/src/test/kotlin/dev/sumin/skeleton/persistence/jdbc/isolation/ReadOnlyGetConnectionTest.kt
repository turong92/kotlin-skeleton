package dev.sumin.skeleton.persistence.jdbc.isolation

import com.zaxxer.hikari.HikariDataSource
import dev.sumin.skeleton.common.GlobalExceptionHandler
import jakarta.servlet.DispatcherType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import java.sql.Connection
import java.sql.SQLTransientConnectionException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

class SwitchableDataSource(target: DataSource) : DelegatingDataSource(target) {
    val connections = AtomicInteger()
    @Volatile var down = false

    override fun getConnection(): Connection {
        connections.incrementAndGet() // 실패하는 시도도 센다 — 실제 풀에서는 connectionTimeout 만큼 기다린 시도다
        if (down) throw SQLTransientConnectionException("pool timeout", "08001")
        return super.getConnection()
    }
}

@RestController
class ConnectionProbeController(private val jdbc: JdbcTemplate) {
    @GetMapping("/no-db")
    fun noDb() = "${TransactionSynchronizationManager.isActualTransactionActive()}"

    @GetMapping("/query")
    fun query() = "${jdbc.queryForObject("select 1", Int::class.java)}"
}

class ReadOnlyGetConnectionTest {
    private val database = HikariDataSource().apply {
        jdbcUrl = "jdbc:h2:mem:${UUID.randomUUID()}"
        transactionIsolation = "TRANSACTION_READ_COMMITTED" // H2 url 로는 격리 수준을 못 고른다
    }
    private val source = SwitchableDataSource(database)

    @AfterEach
    fun close() = database.close()

    private fun withMvc(block: (MockMvc) -> Unit) = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DatabaseIsolationAutoConfiguration::class.java))
        .withBean(GlobalExceptionHandler::class.java)
        .withBean("dataSource", DataSource::class.java, { source })
        .withUserConfiguration(MvcConfig::class.java)
        .withPropertyValues("skeleton.persistence-jdbc.isolation.enabled=true", "skeleton.persistence-jdbc.isolation.read-only-get=true")
        .run { context -> block(MockMvcBuilders.webAppContextSetup(context).build()) }

    @Test
    fun `DB 를 안 쓰는 GET 은 연결을 잡지 않아 DB 장애에도 200`() {
        source.down = true // 새로 뜬 인스턴스가 DB 에 한 번도 못 닿은 상태

        withMvc { mvc ->
            source.connections.set(0)

            val response = mvc.perform(get("/no-db")).andReturn().response

            assertThat(response.status).isEqualTo(200)
            assertThat(response.contentAsString).isEqualTo("true")
            assertThat(source.connections.get()).isZero()
        }
    }

    @Test
    fun `격리 수준 기본값은 Hikari 설정, 없으면 url 로 고르고 DB 에 묻지 않는다`() {
        fun isolationOf(url: String, configured: String? = null): Int {
            val pool = HikariDataSource().apply {
                jdbcUrl = url
                configured?.let { transactionIsolation = it }
            }
            val down = SwitchableDataSource(pool).apply { this.down = true }
            val lazy = DatabaseIsolationAutoConfiguration.readOnlyGetLazyConnections()
                .postProcessAfterInitialization(down, "dataSource") as DataSource

            val isolation = lazy.connection.transactionIsolation

            assertThat(down.connections.get()).isZero()
            return isolation
        }

        assertThat(isolationOf("jdbc:postgresql://db.invalid/app")).isEqualTo(Connection.TRANSACTION_READ_COMMITTED)
        assertThat(isolationOf("jdbc:mysql://db.invalid/app")).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ)
        assertThat(isolationOf("jdbc:postgresql://db.invalid/app", "TRANSACTION_SERIALIZABLE")).isEqualTo(Connection.TRANSACTION_SERIALIZABLE)
    }

    @Test
    fun `DB 를 쓰는 GET 은 그때 연결을 잡고, 장애면 503`() {
        withMvc { mvc ->
            assertThat(mvc.perform(get("/query")).andReturn().response.contentAsString).isEqualTo("1")

            source.down = true
            assertThat(mvc.perform(get("/query")).andReturn().response.status).isEqualTo(503)
            assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty()
        }
    }

    @Test
    fun `REQUEST 가 아닌 디스패치는 감싸지 않는다`() {
        withMvc { mvc ->
            val response = mvc.perform(get("/no-db").with { it.apply { dispatcherType = DispatcherType.FORWARD } }).andReturn().response

            assertThat(response.contentAsString).isEqualTo("false")
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    class MvcConfig {
        @Bean
        fun transactionManager(dataSource: DataSource) = DataSourceTransactionManager(dataSource)

        @Bean
        fun jdbcTemplate(dataSource: DataSource) = JdbcTemplate(dataSource)

        @Bean
        fun connectionProbeController(jdbc: JdbcTemplate) = ConnectionProbeController(jdbc)
    }
}
