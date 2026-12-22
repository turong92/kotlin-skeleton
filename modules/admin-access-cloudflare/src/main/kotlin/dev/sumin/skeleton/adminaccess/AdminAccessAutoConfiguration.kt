package dev.sumin.skeleton.adminaccess

import dev.sumin.skeleton.auth.security.AuthErrorWriter
import dev.sumin.skeleton.common.authz.OperatorAccess
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter

/**
 * `admin-service-caller` 와 같은 방식으로 얹는다: `HttpSecurity` 에 필터를 더하고 `OperatorAccess` 를 감싼다. 설정이 비어 있으면 아무 일도 하지 않는다.
 */
@AutoConfiguration
@EnableConfigurationProperties(AdminAccessProperties::class)
class AdminAccessAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun accessTokenVerifier(properties: AdminAccessProperties): AccessTokenVerifier = AccessTokenVerifier(properties.teamDomain.trim(), properties.aud.trim()) // 비밀에서 온 값의 끝 줄바꿈

    companion object {
        @Bean
        @JvmStatic
        fun adminAccessFilterInstaller(
            properties: ObjectProvider<AdminAccessProperties>,
            verifier: ObjectProvider<AccessTokenVerifier>,
            authErrorWriter: ObjectProvider<AuthErrorWriter>,
        ): BeanPostProcessor = object : BeanPostProcessor {
            override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
                if (bean is HttpSecurity) {
                    val filter = AdminAccessFilter({ properties.getObject() }, { verifier.getObject() }, authErrorWriter.getObject())
                    bean.addFilterBefore(filter, UsernamePasswordAuthenticationFilter::class.java)
                }
                return bean
            }
        }

        @Bean
        @JvmStatic
        fun adminAccessOperatorAccess(properties: ObjectProvider<AdminAccessProperties>): BeanPostProcessor =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
                    if (bean is OperatorAccess && bean !is AdminAccessOperatorAccess && properties.getObject().enabled) AdminAccessOperatorAccess(bean) else bean
            }
    }
}
