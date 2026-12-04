package dev.sumin.skeleton.common.project

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.core.task.TaskDecorator
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.task.ThreadPoolTaskExecutorCustomizer
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotatedTypeMetadata
import tools.jackson.databind.ObjectMapper

/** `skeleton.projects` 에 프로젝트가 하나라도 있을 때만 켜진다 — 비어 있으면 이 모듈은 아무것도 등록하지 않는다 */
class ProjectsConfigured : Condition {
    override fun matches(context: ConditionContext, metadata: AnnotatedTypeMetadata): Boolean = ProjectRegistry.configured(context.environment)
}

/** [ProjectsConfigured] 의 반대 — 목록이 비어 있는 한 서비스 앱에서만 켜지는 옛 방식의 빈에 붙인다 */
class ProjectsNotConfigured : Condition {
    override fun matches(context: ConditionContext, metadata: AnnotatedTypeMetadata): Boolean = !ProjectRegistry.configured(context.environment)
}

@AutoConfiguration
@Conditional(ProjectsConfigured::class)
class ProjectAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun projectRegistry(environment: Environment): ProjectRegistry = ProjectRegistry.from(environment, ProjectConfigKeys.SUPPORTED)

    /** `ForwardedHeaderFilter`(HIGHEST+1) 가 Host 를 푼 **뒤**, 보안 헤더 · CORS 앞 */
    @Bean
    @ConditionalOnMissingBean(name = ["projectFilterRegistration"])
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    fun projectFilterRegistration(registry: ProjectRegistry, objectMapper: ObjectMapper, unscoped: org.springframework.beans.factory.ObjectProvider<ProjectUnscopedPaths>): FilterRegistrationBean<ProjectFilter> =
        FilterRegistrationBean(ProjectFilter(registry, objectMapper, unscoped.orderedStream().toList())).apply { order = Ordered.HIGHEST_PRECEDENCE + 2 }

    /** 서비스 중인 프로젝트가 둘 이상이면 프로젝트를 모르는 기능이 빌드에 있는지 본다 — 모듈마다 가드를 흩뿌리지 않고 이 한 곳에서 */
    @Bean
    @ConditionalOnMissingBean(name = ["projectUnawareFeaturesCheck"])
    fun projectUnawareFeaturesCheck(registry: ProjectRegistry): SmartInitializingSingleton =
        SmartInitializingSingleton { ProjectUnawareFeatures.check(registry) }

    /**
     * MVC 비동기(Callable · DeferredResult 의 실행기)가 일을 제출한 요청의 프로젝트로 돈다.
     * 앱이 자기 `TaskDecorator`(MDC · trace …)를 두었으면 덮어쓰지 않고 **함께** 감싼다 — 실행기에는 데코레이터가 하나뿐이라 여기서 합친다.
     */
    @Bean
    @ConditionalOnMissingBean(name = ["projectTaskExecutorCustomizer"])
    @ConditionalOnClass(ThreadPoolTaskExecutorCustomizer::class)
    fun projectTaskExecutorCustomizer(appDecorators: ObjectProvider<TaskDecorator>): ThreadPoolTaskExecutorCustomizer =
        ThreadPoolTaskExecutorCustomizer { it.setTaskDecorator(ProjectTaskDecorator.around(appDecorators.orderedStream().toList())) }

    /** [ProjectApi] 를 읽는 핸들러 매핑 — 목록이 비어 있으면 이 빈이 없어 표시는 무시된다 */
    @Bean
    @ConditionalOnMissingBean(name = ["projectApiMvcRegistrations"])
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    fun projectApiMvcRegistrations(registry: ProjectRegistry): WebMvcRegistrations = object : WebMvcRegistrations {
        override fun getRequestMappingHandlerMapping(): RequestMappingHandlerMapping = ProjectApiHandlerMapping(registry)
    }
}

/**
 * 프로젝트 `config` 로 실제로 먹는 키(`skeleton.` 아래) — 한 표. 이 밖의 키는 기동 실패다(조용히 무시되면 안 된다).
 * 모듈이 프로젝트별 설정을 더하면 여기에 접두사를 더한다. `web.cors.enabled` 처럼 빈 조건인 값은 프로젝트별이 될 수 없어 뺀다.
 */
object ProjectConfigKeys {
    val SUPPORTED = listOf("auth.jwt.", "auth-session.cookie.", "auth-session.delivery", "auth-session.activity.zone", "web.cors.allowed", "web.cors.allow-", "web.cors.exposed", "web.cors.max-age", "web.cors.path-pattern", "account.mail.", "account.seed.", "auth-social.providers.", "auth-social-x.", "auth-social-apple.", "auth-social-oidc.", "notification-mail.from", "storage.web.key-", "storage.web.guest.", "storage.web.public.", "captcha-turnstile.secret-key", "captcha-turnstile.expected-", "captcha-turnstile.siteverify-url", "captcha-turnstile.timeout", "legal.location", "legal.default-locale", "legal.required", "legal.previous-version-grace", "legal.facts.", "legal.acknowledge-template", "storage-s3.bucket", "storage-s3.region", "storage-s3.endpoint-override", "storage-s3.path-style", "storage-s3.credentials.", "storage-s3.presign.", "storage-s3.public-url.", "storage-s3.key-prefix", "crypto.primary-key-id", "crypto.keys.", "payment.default-provider", "payment.providers.", "payment.routing.country-providers", "payment.webhook.path-token", "payment-toss.", "payment-kakaopay.", "payment-naverpay.", "payment-paddle.", "payment-stripe.", "payment-appstore.", "payment-googleplay.", "dashboard.zone", "dashboard.currency", "dashboard-cloudflare.", "dashboard-ga.", "workspace.mail.", "notification.broadcast.types", "notification.broadcast.channels", "notification.push.types", "notification.advertising.types", "notification.advertising.fallback-zone", "notification.advertising.sender-name", "notification.advertising.body-suffix", "notification.advertising.title-prefix", "notification.advertising.consent-type", "notification.advertising.night-consent-type", "notification.advertising.night-start", "notification.advertising.night-end")
}
