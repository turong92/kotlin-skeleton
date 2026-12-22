package dev.sumin.skeleton.persistence.jdbc.isolation

import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.util.IsolationLevel
import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.project.ProjectRegistry
import java.sql.Connection
import javax.sql.DataSource
import org.springframework.boot.jdbc.DataSourceUnwrapper
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.core.Ordered
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/** DB 장애 격리 — 기본 꺼짐. `skeleton.persistence-jdbc.isolation.enabled` 로 503 분류를, `…read-only-get` 으로 읽기 전용 GET 을 더 켠다. */
@AutoConfiguration(afterName = ["dev.sumin.skeleton.common.PlatformWebAutoConfiguration"])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = ["org.springframework.web.servlet.DispatcherServlet"])
@ConditionalOnProperty(prefix = "skeleton.persistence-jdbc.isolation", name = ["enabled"], havingValue = "true")
@EnableConfigurationProperties(DatabaseIsolationProperties::class)
class DatabaseIsolationAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun databaseUnavailableAdvice(fallback: GlobalExceptionHandler): DatabaseUnavailableAdvice = DatabaseUnavailableAdvice(fallback)

    @Bean
    @ConditionalOnMissingBean(name = ["readOnlyGetConfigurer"])
    @ConditionalOnProperty(prefix = "skeleton.persistence-jdbc.isolation", name = ["read-only-get"], havingValue = "true")
    fun readOnlyGetConfigurer(
        transactions: ObjectProvider<PlatformTransactionManager>,
        projects: ObjectProvider<ProjectRegistry>,
    ): WebMvcConfigurer = object : WebMvcConfigurer {
        override fun addInterceptors(registry: InterceptorRegistry) {
            val requiresProject = projects.ifAvailable?.active?.isNotEmpty() == true
            registry.addInterceptor(ReadOnlyGetInterceptor(transactions.getObject(), requiresProject))
                .order(Ordered.HIGHEST_PRECEDENCE + 10) // 다른 인터셉터가 DB 를 읽기 전에 — 요청당 연결 하나
        }
    }

    companion object {
        /** 읽기 전용 GET 의 트랜잭션이 시작할 때 연결을 잡지 않게 — 첫 SQL 에서 잡는다 (`DataSource` 빈을 [LazyConnectionDataSourceProxy] 로 감싼다) */
        @Bean
        @JvmStatic
        @ConditionalOnProperty(prefix = "skeleton.persistence-jdbc.isolation", name = ["read-only-get"], havingValue = "true")
        fun readOnlyGetLazyConnections(): BeanPostProcessor = object : BeanPostProcessor {
            override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
                if (bean is DataSource && bean !is LazyConnectionDataSourceProxy) lazy(bean) else bean
        }

        // 기본 auto-commit 과 격리 수준을 둘 다 알려 주지 않으면 프록시가 알아내려고 연결해, 기동 뒤 DB 에 한 번도 못 닿은 동안
        // DB 를 안 쓰는 GET 도 connectionTimeout 만큼 기다린다.
        private fun lazy(target: DataSource) = LazyConnectionDataSourceProxy().apply {
            setTargetDataSource(target)
            setDefaultAutoCommit(true)
            defaultIsolation(target)?.let { setDefaultTransactionIsolation(it) }
            afterPropertiesSet()
        }

        /**
         * Hikari `transaction-isolation` 설정, 없으면 url 의 DB 기본값 (서버에서 기본값을 바꿨다면 설정에 적어야 한다).
         * 둘 다 모르면(Hikari 가 아니거나 다른 DB) 비워 둔다 — 틀린 값을 적으면 프록시가 그 격리 수준을 요청한 트랜잭션에 적용하지 않는다.
         */
        private fun defaultIsolation(target: DataSource): Int? {
            val pool = DataSourceUnwrapper.unwrap(target, HikariDataSource::class.java) ?: return null
            pool.transactionIsolation?.let { configured ->
                return IsolationLevel.values().firstOrNull { it.name.equals(configured, true) || "${it.levelId}" == configured }?.levelId
            }
            val url = pool.jdbcUrl.orEmpty()
            return when {
                url.startsWith("jdbc:postgresql:") -> Connection.TRANSACTION_READ_COMMITTED
                url.startsWith("jdbc:mysql:") -> Connection.TRANSACTION_REPEATABLE_READ
                else -> null
            }
        }
    }
}
