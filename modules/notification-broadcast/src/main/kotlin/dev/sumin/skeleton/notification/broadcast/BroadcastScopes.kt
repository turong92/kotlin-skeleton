package dev.sumin.skeleton.notification.broadcast

import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.notification.advertising.AdvertisingGate
import dev.sumin.skeleton.notification.advertising.AdvertisingGates

/**
 * 지금 범위(프로젝트 문맥)의 공지 종류 · 채널 이름 · 푸시 종류 · 광고 게이트. 프로젝트 문맥이 없으면(또는 프로젝트 모드가 아니면) 전역 값 그대로.
 * 프로젝트가 `config` 에 목록을 적으면 공통 목록을 **덮는다**(합치지 않는다); 안 적은 키는 공통 값으로 내려간다.
 */
class BroadcastScopes(
    private val global: BroadcastProperties,
    private val globalPushTypes: Set<String>,
    projects: ProjectRegistry?,
    private val gates: AdvertisingGates,
) {
    private data class PushTypes(val types: List<String> = emptyList())

    private class Own(val types: List<String>, val channels: List<String>, val pushTypes: Set<String>)

    private val own: Map<String, Own> = projects?.active.orEmpty().associate { project ->
        val broadcast = projects!!.bind(project, BROADCAST_PREFIX, BroadcastProperties::class.java)
        val push = projects.bind(project, PUSH_PREFIX, PushTypes::class.java)
        project.id to Own(broadcast.typeList, broadcast.channelList, push.types.map { it.trim() }.toSet())
    }

    private fun scoped(): Own? = ProjectContext.currentOrNull()?.let { own[it.id] }

    fun types(): List<String> = scoped()?.types ?: global.typeList

    /** 설정으로 허용한 채널 이름 (선언 빈이 알리는 이름에 더해진다) */
    fun channels(): List<String> = scoped()?.channels ?: global.channelList

    fun pushTypes(): Set<String> = scoped()?.pushTypes ?: globalPushTypes

    fun gate(): AdvertisingGate = gates.current()

    private companion object {
        const val BROADCAST_PREFIX = "skeleton.notification.broadcast"
        const val PUSH_PREFIX = "skeleton.notification.push"
    }
}
