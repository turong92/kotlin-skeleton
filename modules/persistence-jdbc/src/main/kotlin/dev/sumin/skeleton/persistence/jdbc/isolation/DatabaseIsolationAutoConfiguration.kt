package dev.sumin.skeleton.persistence.jdbc.isolation

import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.project.ProjectRegistry
import org.springframework.beans.factory.ObjectProvider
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
}
