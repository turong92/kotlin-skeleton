package dev.sumin.skeleton.userblock

import dev.sumin.skeleton.common.author.AuthorDirectory
import dev.sumin.skeleton.common.content.UserContentSource
import dev.sumin.skeleton.common.content.UserContents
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
 * 사용자 차단. **모듈 기본은 꺼짐** - `skeleton.user-block.enabled=true` 일 때만 선다. 저장소([UserBlockStore])는 `user-block-jdbc` 가 낸다 -
 * 켰는데 없으면 **시작을 멈추고** 무엇을 하면 되는지 말한다.
 * [BlockedAuthors] 는 저장소만 본다 - 글을 들고 있는 모듈이 이것을 쓰면서 [UserContentSource] 도 내므로, [UserBlocks] 를 거치면 서로를 기다린다.
 * **이 클래스가 `user-block-jdbc` 의 `UserBlockJdbcAutoConfiguration` 이름을 문자열로 가리킨다 - 이름을 바꾸지 않는다.**
 */
@AutoConfiguration(afterName = ["dev.sumin.skeleton.userblock.jdbc.UserBlockJdbcAutoConfiguration"])
@EnableConfigurationProperties(UserBlockProperties::class)
@ConditionalOnProperty(prefix = "skeleton.user-block", name = ["enabled"], havingValue = "true")
class UserBlockAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun blockedAuthors(store: ObjectProvider<UserBlockStore>, properties: UserBlockProperties): BlockedAuthors {
        val present = checkNotNull(store.getIfAvailable()) {
            "skeleton.user-block.enabled=true needs a UserBlockStore - add the user-block-jdbc module " +
                "(implementation(project(\":modules:user-block-jdbc\"))) and its migration"
        }
        check(properties.maxBlocks in 1..MAX_BLOCKS) { "skeleton.user-block.max-blocks must be between 1 and $MAX_BLOCKS" }
        check(properties.rateLimit.capacity >= 1) { "skeleton.user-block.rate-limit.capacity must be at least 1" }
        return BlockedAuthors(present)
    }

    @Bean
    @ConditionalOnMissingBean
    fun userBlocks(
        @Suppress("UNUSED_PARAMETER") checked: BlockedAuthors,
        store: UserBlockStore,
        sources: ObjectProvider<UserContentSource>,
        authors: ObjectProvider<AuthorDirectory>,
        limits: ObjectProvider<RateLimitStore>,
        time: ObjectProvider<TimeProvider>,
        properties: UserBlockProperties,
    ): UserBlocks = UserBlocks(
        store, UserContents(sources.orderedStream().toList()), { authors.getIfAvailable { AuthorDirectory.NONE } },
        limits.getIfAvailable { InMemoryFixedWindowRateLimitStore() }, time.getIfAvailable { TimeProvider.systemUtc() }, properties,
    )

    @Bean
    @ConditionalOnMissingBean
    fun userBlockErasure(@Suppress("UNUSED_PARAMETER") checked: BlockedAuthors, store: UserBlockStore): UserBlockErasure = UserBlockErasure(store)

    private companion object {
        const val MAX_BLOCKS = 1000
    }
}
