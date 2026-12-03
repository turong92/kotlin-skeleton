package dev.sumin.skeleton.screening

import dev.sumin.skeleton.common.authz.NoOpOperatorAuditLog
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.authz.PermissionDeclaration
import dev.sumin.skeleton.common.time.TimeProvider
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

/**
 * 말 걸러내기. **모듈 기본은 꺼짐** - `skeleton.screening.enabled=true` 일 때만 선다. 저장소([ScreeningStore])는 `screening-jdbc` 가 낸다 -
 * 켰는데 없으면 **시작을 멈추고** 무엇을 하면 되는지 말한다.
 * **이 클래스가 `screening-jdbc` 의 `ScreeningJdbcAutoConfiguration` 이름을 문자열로 가리킨다 - 이름을 바꾸지 않는다.**
 */
@AutoConfiguration(afterName = ["dev.sumin.skeleton.screening.jdbc.ScreeningJdbcAutoConfiguration"])
@EnableConfigurationProperties(ScreeningProperties::class)
@ConditionalOnProperty(prefix = "skeleton.screening", name = ["enabled"], havingValue = "true")
class ScreeningAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = ["screeningPermissionDeclaration"])
    fun screeningPermissionDeclaration(): PermissionDeclaration = ScreeningPermissions.declaration()

    @Bean
    fun screeningSetupCheck(store: ObjectProvider<ScreeningStore>, properties: ScreeningProperties): ScreeningSetupCheck {
        check(store.getIfAvailable() != null) {
            "skeleton.screening.enabled=true needs a ScreeningStore - add the screening-jdbc module " +
                "(implementation(project(\":modules:screening-jdbc\"))) and its migrations"
        }
        check(properties.minTermLength in 1..properties.maxTermLength) { "skeleton.screening.min-term-length must be between 1 and max-term-length" }
        return ScreeningSetupCheck
    }

    @Bean
    @ConditionalOnMissingBean
    fun screening(
        @Suppress("UNUSED_PARAMETER") setup: ScreeningSetupCheck,
        store: ScreeningStore,
        audit: ObjectProvider<OperatorAuditLog>,
        time: ObjectProvider<TimeProvider>,
        properties: ScreeningProperties,
    ): Screening = Screening(store, audit.getIfAvailable { NoOpOperatorAuditLog() }, time.getIfAvailable { TimeProvider.systemUtc() }, properties)
}

/** 설정 검사가 끝났다는 표지 - 이 빈을 받는 빈은 검사를 먼저 거친다 */
object ScreeningSetupCheck
