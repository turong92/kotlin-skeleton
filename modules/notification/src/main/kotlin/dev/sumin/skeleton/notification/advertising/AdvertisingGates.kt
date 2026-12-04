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
            val problems = buildList {
                addAll(gate.problems())
                if (gate.enabled) {
                    // 동의 어댑터(`notification-legal`)와 메일 감싸기는 공통 `types` 키를 보고 선다 - 공통이 꺼져 있으면 프로젝트 광고는 동의 판정 없이 도는 길이 생긴다
                    if (!global.enabled) add("skeleton.notification.advertising.types must be set too (the consent adapters stand on the common key)")
                    // 수신 거부 문구는 서비스마다 다르다 - 공통 값을 몰래 물려받아 다른 서비스의 안내가 나가지 않게 직접 적게 한다
                    if (registry.ownValue(project, "notification.advertising.body-suffix") == null) add("body-suffix must be written in the project's own config (the common one is not inherited)")
                }
            }
            check(problems.isEmpty()) { "${ProjectRegistry.PROPERTY}.${project.id}.config.notification.advertising is not configured completely: ${problems.joinToString("; ")}" }
            project.id to gate
        }
    }.orEmpty()

    fun current(): AdvertisingGate = ProjectContext.currentOrNull()?.let { own[it.id] } ?: global

    /** 전역이든 어느 프로젝트든 광고 종류가 하나라도 켜져 있나(푸시 만료 시간 같은 기동 검사용) */
    fun anyEnabled(): Boolean = global.enabled || own.values.any { it.enabled }

    /** 광고 설정을 직접 적은 프로젝트 id - 프로젝트 문맥 없이 도는 일(한 표를 모든 프로젝트가 같이 쓰는 훑기 등)이 틀린 게이트를 쓰지 않게 기동 때 막는 데 쓴다 */
    fun projectsWithOwnGate(): Set<String> = own.keys

    private companion object {
        const val PREFIX = "skeleton.notification.advertising"
        const val CONFIG_PREFIX = "notification.advertising."
    }
}
