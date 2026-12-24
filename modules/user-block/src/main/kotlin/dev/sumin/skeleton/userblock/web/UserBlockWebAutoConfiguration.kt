package dev.sumin.skeleton.userblock.web

import dev.sumin.skeleton.userblock.UserBlockAutoConfiguration
import dev.sumin.skeleton.userblock.UserBlocks
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Bean

/** 차단 경로 - 서블릿 웹 앱이고 Spring Security(호출자)가 클래스패스에 있고 모듈이 켜져 있을 때만. 인증은 앱의 보안 설정이 건다 */
@AutoConfiguration(after = [UserBlockAutoConfiguration::class])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = ["org.springframework.security.core.Authentication"])
class UserBlockWebAutoConfiguration {
    @Bean
    @ConditionalOnBean(UserBlocks::class)
    @ConditionalOnMissingBean
    fun userBlockController(blocks: UserBlocks): UserBlockController = UserBlockController(blocks)
}
