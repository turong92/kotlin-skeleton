package dev.sumin.skeleton.follow

import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore
import dev.sumin.skeleton.common.web.RateLimitStore
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

/**
 * 대상 팔로우. **모듈 기본은 꺼짐** - `skeleton.follow.enabled=true` 일 때만 선다. 켰는데 저장소 · 상한 · [FollowTargetSource] 가 없으면
 * **시작을 멈추고** 무엇을 하면 되는지 말한다.
 * **이 클래스가 `follow-jdbc` 의 `FollowJdbcAutoConfiguration` 이름을 문자열로 가리킨다 - 이름을 바꾸지 않는다.**
 */
@AutoConfiguration(afterName = ["dev.sumin.skeleton.follow.jdbc.FollowJdbcAutoConfiguration"])
@EnableConfigurationProperties(FollowProperties::class)
@ConditionalOnProperty(prefix = "skeleton.follow", name = ["enabled"], havingValue = "true")
class FollowAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun follows(
        store: ObjectProvider<FollowStore>,
        sources: ObjectProvider<FollowTargetSource>,
        limits: ObjectProvider<RateLimitStore>,
        time: ObjectProvider<TimeProvider>,
        properties: FollowProperties,
    ): Follows {
        val present = checkNotNull(store.getIfAvailable()) {
            "skeleton.follow.enabled=true needs a FollowStore - add the follow-jdbc module " +
                "(implementation(project(\":modules:follow-jdbc\"))) and its migration"
        }
        check((properties.maxPerAccount ?: 0) >= 1) { "skeleton.follow.max-per-account is required and must be at least 1 - it has no default" }
        check(properties.rateLimit.capacity >= 1) { "skeleton.follow.rate-limit.capacity must be at least 1" }
        check(properties.rateLimit.window.toMillis() >= 1) { "skeleton.follow.rate-limit.window must be positive" }
        return Follows(
            present, FollowTargets(sources.orderedStream().toList()),
            limits.getIfAvailable { InMemoryFixedWindowRateLimitStore() }, time.getIfAvailable { TimeProvider.systemUtc() }, properties,
        )
    }

    /** [Follows] 가 먼저 서야 빠진 저장소를 그쪽이 말한다 */
    @Bean
    @ConditionalOnMissingBean
    fun followErasure(@Suppress("UNUSED_PARAMETER") checked: Follows, store: FollowStore): FollowErasure = FollowErasure(store)
}
