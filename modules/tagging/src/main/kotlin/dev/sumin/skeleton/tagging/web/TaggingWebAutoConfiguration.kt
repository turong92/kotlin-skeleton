package dev.sumin.skeleton.tagging.web

import dev.sumin.skeleton.common.web.PublicEndpointContributor
import dev.sumin.skeleton.tagging.ContentTags
import dev.sumin.skeleton.tagging.TaggingAutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Bean

/** 목록을 읽는 경로 하나 - 서블릿 웹 앱이고 모듈이 켜져 있을 때만. 로그인해야 하는지는 앱의 보안 설정이 건다 */
@AutoConfiguration(after = [TaggingAutoConfiguration::class])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnBean(ContentTags::class)
class TaggingWebAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun tagController(tags: ContentTags): TagController = TagController(tags)

    @Bean
    @ConditionalOnMissingBean(name = ["taggingPublicEndpointContributor"])
    @ConditionalOnProperty(prefix = "skeleton.tagging.http", name = ["public-endpoint"], havingValue = "true")
    fun taggingPublicEndpointContributor(): PublicEndpointContributor =
        PublicEndpointContributor { registry -> registry.add("GET", "/api/v1/tags/*") }
}
