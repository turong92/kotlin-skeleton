package dev.sumin.skeleton.persistence.jdbc.isolation

import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.WithoutReadOnlyGet
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.jdbc.CannotGetJdbcConnectionException
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType
import org.springframework.mock.web.MockAsyncContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.Callable

@RestController
class ProbeController {
    private fun state() = "${TransactionSynchronizationManager.isActualTransactionActive()}:${TransactionSynchronizationManager.isCurrentTransactionReadOnly()}"

    @GetMapping("/read")
    fun read() = state()

    @PostMapping("/write")
    fun write() = state()

    @WithoutReadOnlyGet
    @GetMapping("/writing-get")
    fun writingGet() = state()

    @GetMapping("/async")
    fun async(): Callable<String> = Callable { "done" }

    @GetMapping("/down")
    fun down(): String = throw CannotGetJdbcConnectionException("down")
}

class DatabaseIsolationAutoConfigurationTest {
    private val database = EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build()

    @AfterEach
    fun close() = database.shutdown()

    private val runner = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DatabaseIsolationAutoConfiguration::class.java))
        .withBean(GlobalExceptionHandler::class.java)
        .withBean(DataSourceTransactionManager::class.java, database)

    private fun withMvc(vararg properties: String, block: (MockMvc) -> Unit) =
        runner.withUserConfiguration(MvcConfig::class.java).withPropertyValues(*properties).run { context ->
            block(MockMvcBuilders.webAppContextSetup(context).build())
        }

    @Test
    fun `기본은 꺼짐`() {
        runner.run { context ->
            assertThat(context).doesNotHaveBean(DatabaseUnavailableAdvice::class.java)
            assertThat(context).doesNotHaveBean("readOnlyGetConfigurer")
        }
    }

    @Test
    fun `켜면 503 만 - 읽기 전용 GET 은 따로 켠다`() {
        withMvc("skeleton.persistence-jdbc.isolation.enabled=true") { mvc ->
            assertThat(mvc.perform(get("/down")).andReturn().response.status).isEqualTo(503)
            assertThat(mvc.perform(get("/read")).andReturn().response.contentAsString).isEqualTo("false:false")
        }
    }

    @Test
    fun `GET 은 읽기 전용 트랜잭션, POST 와 표시한 GET 은 아니다`() {
        withMvc(*READ_ONLY) { mvc ->
            assertThat(mvc.perform(get("/read")).andReturn().response.contentAsString).isEqualTo("true:true")
            assertThat(mvc.perform(post("/write")).andReturn().response.contentAsString).isEqualTo("false:false")
            assertThat(mvc.perform(get("/writing-get")).andReturn().response.contentAsString).isEqualTo("false:false")
            assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty()
        }
    }

    @Test
    fun `비동기 응답은 요청 스레드를 놓기 전에 트랜잭션을 닫는다`() {
        withMvc(*READ_ONLY) { mvc ->
            val started = mvc.perform(get("/async")).andReturn()

            assertThat(started.request.asyncContext).isInstanceOf(MockAsyncContext::class.java)
            assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty()
            assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse()

            mvc.perform(asyncDispatch(started))
            assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty()
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.web.servlet.config.annotation.EnableWebMvc
    class MvcConfig {
        @org.springframework.context.annotation.Bean
        fun probeController() = ProbeController()
    }

    private companion object {
        val READ_ONLY = arrayOf("skeleton.persistence-jdbc.isolation.enabled=true", "skeleton.persistence-jdbc.isolation.read-only-get=true")
    }
}
