package dev.sumin.skeleton.notification.push

import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry

/**
 * 지금 범위(프로젝트 문맥)에서 푸시로도 갈 알림 종류. 프로젝트가 `config` 에 `notification.push.types` 를 적으면 공통 목록을 **덮는다**;
 * 안 적었거나 프로젝트 문맥이 없으면 공통 값 그대로.
 */
class PushTypeScopes(
    private val global: PushProperties,
    projects: ProjectRegistry?,
) {
    private val own: Map<String, Set<String>> = projects?.let { registry ->
        registry.active.associate { it.id to registry.bind(it, PREFIX, PushProperties::class.java).pushTypes.toSet() }
    }.orEmpty()

    fun current(): Set<String> = ProjectContext.currentOrNull()?.let { own[it.id] } ?: global.pushTypes.toSet()

    private companion object {
        const val PREFIX = "skeleton.notification.push"
    }
}
