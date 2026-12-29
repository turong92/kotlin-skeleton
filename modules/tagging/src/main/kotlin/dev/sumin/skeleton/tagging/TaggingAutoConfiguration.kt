package dev.sumin.skeleton.tagging

import dev.sumin.skeleton.common.time.TimeProvider
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

/**
 * 정해 둔 목록의 태그. **모듈 기본은 꺼짐** - `skeleton.tagging.enabled=true` 일 때만 선다. 저장소([TagStore])는 `tagging-jdbc` 가 낸다 -
 * 켰는데 없으면 **시작을 멈추고** 무엇을 하면 되는지 말한다.
 * **이 클래스가 `tagging-jdbc` 의 `TaggingJdbcAutoConfiguration` 이름을 문자열로 가리킨다 - 이름을 바꾸지 않는다.**
 */
@AutoConfiguration(afterName = ["dev.sumin.skeleton.tagging.jdbc.TaggingJdbcAutoConfiguration"])
@EnableConfigurationProperties(TaggingProperties::class)
@ConditionalOnProperty(prefix = "skeleton.tagging", name = ["enabled"], havingValue = "true")
class TaggingAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun contentTags(store: ObjectProvider<TagStore>, properties: TaggingProperties, time: ObjectProvider<TimeProvider>): ContentTags {
        val present = checkNotNull(store.getIfAvailable()) {
            "skeleton.tagging.enabled=true needs a TagStore - add the tagging-jdbc module " +
                "(implementation(project(\":modules:tagging-jdbc\"))) and its migration"
        }
        return ContentTags(present, properties, time.getIfAvailable { TimeProvider.systemUtc() })
    }
}
