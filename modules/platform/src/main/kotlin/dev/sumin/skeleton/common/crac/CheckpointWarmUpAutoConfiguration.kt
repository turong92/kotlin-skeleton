package dev.sumin.skeleton.common.crac

import org.crac.Context
import org.crac.Core
import org.crac.Resource
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean

/**
 * `org.crac:crac` 이 클래스패스에 있을 때만(`-Pcrac` 빌드) 선다 — 일반 실행 · 시험 · 네이티브에서는 아무것도 하지 않는다.
 * 예열할 것을 선언하지 않으면([CheckpointWarmUpProperties.enabled]) 서 있어도 체크포인트에서 아무 일도 하지 않는다.
 */
@AutoConfiguration
@ConditionalOnClass(name = ["org.crac.Resource"])
@EnableConfigurationProperties(CheckpointWarmUpProperties::class)
class CheckpointWarmUpAutoConfiguration {
    // CRaC 는 등록된 자원을 약한 참조로 쥔다 — 빈으로 살아 있어야 한다
    @Bean
    fun checkpointWarmUpResource(context: ApplicationContext, properties: CheckpointWarmUpProperties): CheckpointWarmUpResource =
        CheckpointWarmUpResource(context, properties)
}

/**
 * `-Dspring.context.checkpoint=onRefresh` 의 체크포인트는 컨텍스트 refresh 끝(빈이 다 만들어진 뒤)에, 웹 서버를 열기 전 라이프사이클 시작보다 앞서 불린다.
 * CRaC 는 나중에 등록한 자원의 `beforeCheckpoint` 를 먼저 부른다 — DB 풀을 비우는 앱 자원 같은 것은 빈이 만들어질 때 등록되므로, 예열이 풀을 다시 열기 전에 끝나도록
 * 모든 싱글톤이 만들어진 뒤(`afterSingletonsInstantiated`)에 등록해 맨 먼저 돌게 한다.
 */
class CheckpointWarmUpResource(private val context: ApplicationContext, private val properties: CheckpointWarmUpProperties) : Resource, SmartInitializingSingleton {
    override fun afterSingletonsInstantiated() {
        if (properties.enabled) Core.getGlobalContext().register(this)
    }

    override fun beforeCheckpoint(context: Context<out Resource>?) = CheckpointWarmUp.beforeCheckpoint(this.context, properties)

    override fun afterRestore(context: Context<out Resource>?) {}
}
