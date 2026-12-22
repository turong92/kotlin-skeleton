package dev.sumin.skeleton.persistence.jdbc.isolation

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
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import java.sql.Connection
import java.sql.SQLTransientConnectionException
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

class SwitchableDataSource(target: DataSource) : DelegatingDataSource(target) {
    val connections = AtomicInteger()
    @Volatile var down = false

    override fun getConnection(): Connection {
        if (down) throw SQLTransientConnectionException("pool timeout", "08001")
        connections.incrementAndGet()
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
    private val database = EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build()
    private val source = SwitchableDataSource(database)

    @AfterEach
    fun close() = database.shutdown()

    private fun withMvc(block: (MockMvc) -> Unit) = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DatabaseIsolationAutoConfiguration::class.java))
        .withBean(GlobalExceptionHandler::class.java)
        .withBean("dataSource", DataSource::class.java, { source })
        .withUserConfiguration(MvcConfig::class.java)
        .withPropertyValues("skeleton.persistence-jdbc.isolation.enabled=true", "skeleton.persistence-jdbc.isolation.read-only-get=true")
        .run { context -> block(MockMvcBuilders.webAppContextSetup(context).build()) }

    @Test
    fun `DB 를 안 쓰는 GET 은 연결을 잡지 않아 DB 장애에도 200`() {
        withMvc { mvc ->
            source.down = true
            source.connections.set(0)

            val response = mvc.perform(get("/no-db")).andReturn().response

            assertThat(response.status).isEqualTo(200)
            assertThat(response.contentAsString).isEqualTo("true")
            assertThat(source.connections.get()).isZero()
        }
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
