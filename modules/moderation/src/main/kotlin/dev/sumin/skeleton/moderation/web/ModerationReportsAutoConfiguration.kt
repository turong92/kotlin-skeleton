package dev.sumin.skeleton.moderation.web

import dev.sumin.skeleton.common.content.UserContentSource
import dev.sumin.skeleton.common.content.UserContents
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.InMemoryFixedWindowRateLimitStore
import dev.sumin.skeleton.common.web.RateLimitStore
import dev.sumin.skeleton.moderation.ContentReports
import dev.sumin.skeleton.moderation.Moderation
import dev.sumin.skeleton.moderation.ModerationAutoConfiguration
import dev.sumin.skeleton.moderation.ModerationProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Bean

/** 사용자 신고 경로 - 서블릿 웹 앱이고 Spring Security 가 있고 `skeleton.moderation.reports.enabled=true` 일 때만(기본 꺼짐 → 404) */
@AutoConfiguration(after = [ModerationAutoConfiguration::class])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = ["org.springframework.security.core.Authentication"])
@ConditionalOnProperty(prefix = "skeleton.moderation.reports", name = ["enabled"], havingValue = "true")
class ModerationReportsAutoConfiguration {
    @Bean
    @ConditionalOnBean(Moderation::class)
    @ConditionalOnMissingBean
    fun contentReports(
        moderation: Moderation,
        sources: ObjectProvider<UserContentSource>,
        limits: ObjectProvider<RateLimitStore>,
        time: ObjectProvider<TimeProvider>,
        properties: ModerationProperties,
    ): ContentReports = ContentReports(
        moderation,
        UserContents(sources.orderedStream().toList()),
        limits.getIfAvailable { InMemoryFixedWindowRateLimitStore() },
        time.getIfAvailable { TimeProvider.systemUtc() },
        properties.reports,
    )

    @Bean
    @ConditionalOnBean(ContentReports::class)
    @ConditionalOnMissingBean
    fun reportController(reports: ContentReports): ReportController = ReportController(reports)
}
