package dev.sumin.skeleton.adminservice

import dev.sumin.skeleton.auth.security.AuthErrorWriter
import dev.sumin.skeleton.common.authz.OperatorAccess
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter

/**
 * `auth` 의 보안 체인을 바꾸지 않고 얹는다: 체인을 만드는 `HttpSecurity` 에 필터를 더하고, 운영자 판정(`OperatorAccess`)을 감싼다.
 * 필터는 빈이 아니다(빈이면 서블릿 필터로도 한 번 더 등록된다). 설정이 비어 있으면 둘 다 아무 일도 하지 않는다.
 */
@AutoConfiguration
@EnableConfigurationProperties(AdminServiceProperties::class)
class AdminServiceAutoConfiguration {
    companion object {
        @Bean
        @JvmStatic
        fun adminServiceFilterInstaller(properties: ObjectProvider<AdminServiceProperties>, authErrorWriter: ObjectProvider<AuthErrorWriter>): BeanPostProcessor =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
                    // JWT 필터도 UsernamePasswordAuthenticationFilter 앞에 같은 순서로 더해지고 나중에 더한 것이 뒤에 선다 - 이 필터가 먼저 인증하면 JWT 필터는 건너뛴다
                    if (bean is HttpSecurity) bean.addFilterBefore(AdminServiceAuthenticationFilter({ properties.getObject() }, authErrorWriter.getObject()), UsernamePasswordAuthenticationFilter::class.java)
                    return bean
                }
            }

        @Bean
        @JvmStatic
        fun adminServiceOperatorAccess(properties: ObjectProvider<AdminServiceProperties>): BeanPostProcessor =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
                    if (bean is OperatorAccess && bean !is AdminServiceOperatorAccess) AdminServiceOperatorAccess(bean) { properties.getObject().permissions } else bean
            }
    }
}
