package dev.sumin.skeleton.adminservicetest

import dev.sumin.skeleton.auth.security.AuthErrorWriter
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorRef
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.Authentication
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper

// 모듈 패키지 밖에 둔다 - 모듈 클래스는 컴포넌트 스캔이 아니라 AutoConfiguration 으로만 들어온다
@SpringBootApplication
class AdminServiceTestApplication

/** 앱의 보안 체인을 흉내 낸다 - 모두 인증 필요(익명 401). 필터는 앱이 아니라 모듈이 끼운다 */
@Configuration(proxyBeanMethods = false)
class AdminServiceTestSecurity {
    @Bean
    fun authErrorWriter(objectMapper: ObjectMapper) = AuthErrorWriter(objectMapper)

    /** 앱의 판정 — 누구에게나 `delegate.read` 하나 */
    @Bean
    fun operatorAccess(): OperatorAccess = object : OperatorAccess {
        override fun permissionsOf(ref: OperatorRef): Set<String> = setOf("delegate.read")
    }

    @Bean
    fun chain(http: HttpSecurity, writer: AuthErrorWriter): SecurityFilterChain =
        http.csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .exceptionHandling { it.authenticationEntryPoint { _, response, _ -> writer.writeUnauthorized(response) } }
            .authorizeHttpRequests { it.anyRequest().authenticated() }
            .build()
}

@RestController
@RequestMapping("/api/v1")
class AdminServicePingController(private val access: OperatorAccess) {
    @GetMapping("/admin/ping")
    fun admin(auth: Authentication, @RequestParam(required = false) about: String?) = mapOf(
        "name" to auth.name,
        "type" to auth.javaClass.simpleName,
        "permissions" to access.permissionsOf(OperatorRef(about ?: auth.name)).sorted(),
    )

    @GetMapping("/other/ping")
    fun other(auth: Authentication) = mapOf("name" to auth.name)
}
