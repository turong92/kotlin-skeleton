package dev.sumin.skeleton.notification.advertising

import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.time.TimeProvider

/**
 * 지금 범위의 광고 게이트. 프로젝트 문맥이 있고 그 프로젝트가 `config` 에 `notification.advertising.*` 를 **직접** 적었으면 그 값으로 만든 게이트,
 * 아니면 전역 [global] 게이트(프로젝트가 없는 앱은 늘 이쪽 - 지금과 같다). 정책 · 시간대 · 시계는 모든 게이트가 같은 것을 쓴다.
 * 프로젝트 게이트의 구성 오류(`types` 를 켰는데 `sender-name` 없음 등)는 만들 때, 곧 기동 때 프로젝트 이름과 함께 실패한다.
 */
class AdvertisingGates(
    private val global: AdvertisingGate,
    projects: ProjectRegistry?,
    policy: AdvertisingConsentPolicy?,
    zones: AdvertisingRecipientZones?,
    time: TimeProvider,
) {
    private val own: Map<String, AdvertisingGate> = projects?.let { registry ->
        registry.active.filter { registry.hasOwnConfig(it, CONFIG_PREFIX) }.associate { project ->
            val gate = AdvertisingGate(registry.bind(project, PREFIX, AdvertisingProperties::class.java), policy, zones, time)
            val problems = gate.problems()
            check(problems.isEmpty()) { "${ProjectRegistry.PROPERTY}.${project.id}.config.notification.advertising is not configured completely: ${problems.joinToString("; ")}" }
            project.id to gate
        }
    }.orEmpty()

    fun current(): AdvertisingGate = ProjectContext.currentOrNull()?.let { own[it.id] } ?: global

    private companion object {
        const val PREFIX = "skeleton.notification.advertising"
        const val CONFIG_PREFIX = "notification.advertising."
    }
}
