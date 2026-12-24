package dev.sumin.skeleton.moderation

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
 * 신고 · 자동 숨김 · 운영자 처리. **모듈 기본은 꺼짐** - `skeleton.moderation.enabled=true` 일 때만 선다. 저장소(`ModerationStore`)와 일 넣기(`ModerationTasks`)는
 * `moderation-jdbc` 가 낸다 - 켰는데 없으면 **시작을 멈추고** 무엇을 하면 되는지 말한다.
 * **이 클래스가 `moderation-jdbc` 의 `ModerationJdbcAutoConfiguration` 이름을 문자열로 가리킨다 - 이름을 바꾸지 않는다.**
 */
@AutoConfiguration(afterName = ["dev.sumin.skeleton.moderation.jdbc.ModerationJdbcAutoConfiguration"])
@EnableConfigurationProperties(ModerationProperties::class)
@ConditionalOnProperty(prefix = "skeleton.moderation", name = ["enabled"], havingValue = "true")
class ModerationAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = ["moderationPermissionDeclaration"])
    fun moderationPermissionDeclaration(): PermissionDeclaration = ModerationPermissions.declaration()

    @Bean
    fun moderationSetupCheck(store: ObjectProvider<ModerationStore>, tasks: ObjectProvider<ModerationTasks>, properties: ModerationProperties): ModerationSetupCheck {
        check(store.getIfAvailable() != null && tasks.getIfAvailable() != null) {
            "skeleton.moderation.enabled=true needs a ModerationStore and ModerationTasks - add the moderation-jdbc module " +
                "(implementation(project(\":modules:moderation-jdbc\"))) and its migrations"
        }
        check(properties.autoHideThreshold >= 1) { "skeleton.moderation.auto-hide-threshold must be at least 1" }
        check(properties.queue.defaultLimit in 1..properties.queue.maxLimit) { "skeleton.moderation.queue.default-limit must be between 1 and max-limit" }
        check(properties.reports.rateLimit.capacity >= 1) { "skeleton.moderation.reports.rate-limit.capacity must be at least 1" }
        check(properties.reports.reasons.isNotEmpty() && properties.reports.reasons.all { it.isNotBlank() && it.length <= 64 }) {
            "skeleton.moderation.reports.reasons needs at least one reason, each 1..64 characters"
        }
        return ModerationSetupCheck
    }

    @Bean
    @ConditionalOnMissingBean
    fun moderation(
        @Suppress("UNUSED_PARAMETER") setup: ModerationSetupCheck,
        store: ModerationStore,
        tasks: ModerationTasks,
        audit: ObjectProvider<OperatorAuditLog>,
        time: ObjectProvider<TimeProvider>,
        properties: ModerationProperties,
        listeners: ObjectProvider<ModerationListener>,
    ): Moderation = Moderation(store, tasks, audit.getIfAvailable { NoOpOperatorAuditLog() }, time.getIfAvailable { TimeProvider.systemUtc() }, properties) {
        listeners.orderedStream().toList()
    }

    @Bean
    @ConditionalOnMissingBean
    fun moderationVisibility(
        @Suppress("UNUSED_PARAMETER") setup: ModerationSetupCheck,
        store: ModerationStore,
    ): ModerationVisibility = ModerationVisibility(store)

    @Bean
    @ConditionalOnMissingBean
    fun moderationErasure(@Suppress("UNUSED_PARAMETER") setup: ModerationSetupCheck, store: ModerationStore): ModerationErasure = ModerationErasure(store)
}

/** 설정 검사가 끝났다는 표지 - 이 빈을 받는 빈은 검사를 먼저 거친다 */
object ModerationSetupCheck
