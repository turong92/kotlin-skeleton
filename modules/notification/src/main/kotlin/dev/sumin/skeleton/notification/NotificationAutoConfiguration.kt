package dev.sumin.skeleton.notification

import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.notification.advertising.AdvertisingConsentPolicy
import dev.sumin.skeleton.notification.advertising.AdvertisingGate
import dev.sumin.skeleton.notification.advertising.AdvertisingGates
import dev.sumin.skeleton.notification.advertising.AdvertisingProperties
import dev.sumin.skeleton.notification.advertising.AdvertisingRecipientZones
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment
import org.springframework.scheduling.TaskScheduler

/** 옛 접두사 - 거부용이지 살아 있는 설정이 아니다(접두사 표 시험이 `.bind("…")` 리터럴만 센다) */
private const val OLD_ADVERTISING_PREFIX = "skeleton.notification.push.advertising"

@AutoConfiguration
@EnableConfigurationProperties(NotificationRetentionProperties::class, NotificationPreferencesProperties::class, AdvertisingProperties::class)
class NotificationAutoConfiguration {
    /**
     * 옛 설정 키(`skeleton.notification.push.advertising-types` · `push.advertising.*`)가 남아 있으면 **시작을 멈춘다** - 새 접두사로 옮기지 않으면 조용히 무시되어
     * 광고 종류가 비고, 그러면 광고가 동의 확인 없이 나갈 수 있다.
     */
    @Bean
    fun legacyAdvertisingKeysGuard(environment: Environment): LegacyAdvertisingKeysGuard {
        val binder = Binder.get(environment)
        val old = listOfNotNull(
            "skeleton.notification.push.advertising-types".takeIf { binder.bind(it, Bindable.listOf(String::class.java)).isBound },
            "skeleton.notification.push.advertising.*".takeIf { binder.bind(OLD_ADVERTISING_PREFIX, Bindable.mapOf(String::class.java, Any::class.java)).isBound },
        )
        check(old.isEmpty()) { "old advertising settings found (${old.joinToString()}) - move them under skeleton.notification.advertising.* (they would be ignored and ads could go out without a consent check)" }
        return LegacyAdvertisingKeysGuard
    }

    /**
     * 광고 규칙 - 광고 종류(`skeleton.notification.advertising.types`)를 설정했는데 동의 정책 빈 · `fallback-zone` · `sender-name` 이 없으면 **시작을 멈춘다**
     * (동의 확인 없이 광고가 나가는 구성이 조용히 생기지 않게). 광고 종류가 없으면 아무 검사도 하지 않고 게이트는 늘 「광고 아님」이다.
     */
    @Bean
    @ConditionalOnMissingBean
    fun advertisingGate(
        properties: AdvertisingProperties,
        policy: ObjectProvider<AdvertisingConsentPolicy>,
        zones: ObjectProvider<AdvertisingRecipientZones>,
        time: ObjectProvider<TimeProvider>,
    ): AdvertisingGate {
        val gate = AdvertisingGate(properties, policy.getIfAvailable(), zones.getIfAvailable(), time.getIfAvailable { TimeProvider.systemUtc() })
        val problems = gate.problems()
        check(problems.isEmpty()) { "skeleton.notification.advertising is not configured completely: ${problems.joinToString("; ")}" }
        return gate
    }

    /** 지금 범위(프로젝트 문맥)의 광고 게이트 - 프로젝트가 자기 광고 설정을 적었으면 그 게이트, 아니면 위 전역 게이트. 프로젝트 게이트의 구성 오류는 여기서(기동 때) 잡는다 */
    @Bean
    @ConditionalOnMissingBean
    fun advertisingGates(
        advertisingGate: AdvertisingGate,
        projects: ObjectProvider<ProjectRegistry>,
        policy: ObjectProvider<AdvertisingConsentPolicy>,
        zones: ObjectProvider<AdvertisingRecipientZones>,
        time: ObjectProvider<TimeProvider>,
    ): AdvertisingGates =
        AdvertisingGates(advertisingGate, projects.getIfAvailable(), policy.getIfAvailable(), zones.getIfAvailable(), time.getIfAvailable { TimeProvider.systemUtc() })

    /** 채널(푸시 …)이 전달 과정을 알릴 곳 - 빈으로 올라온 [NotificationDeliveryHook] 들을 모은다. 고리가 없으면 아무 일도 안 한다 */
    @Bean
    @ConditionalOnMissingBean
    fun notificationDeliveryHooks(hooks: ObjectProvider<NotificationDeliveryHook>): NotificationDeliveryHooks =
        NotificationDeliveryHooks { hooks.orderedStream().toList() }

    @Bean
    @ConditionalOnMissingBean(NotificationRecipientResolver::class)
    fun notificationRecipientResolver(): NotificationRecipientResolver =
        DefaultNotificationRecipientResolver()

    @Bean
    @ConditionalOnMissingBean(NotificationInboxRepository::class)
    fun notificationInboxRepository(): NotificationInboxRepository =
        InMemoryNotificationInboxRepository()

    @Bean
    @ConditionalOnMissingBean(NotificationMuteRepository::class)
    fun notificationMuteRepository(): NotificationMuteRepository =
        InMemoryNotificationMuteRepository()

    @Bean
    @ConditionalOnMissingBean(NotificationBroker::class)
    fun notificationBroker(
        notificationInboxRepository: NotificationInboxRepository,
        notificationRecipientResolver: NotificationRecipientResolver,
        notificationMuteRepository: NotificationMuteRepository,
        preferences: NotificationPreferencesProperties,
    ): NotificationBroker =
        InMemoryNotificationBroker(notificationInboxRepository, notificationRecipientResolver, notificationMuteRepository, preferences.mutableTypes)

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "skeleton.notification.retention", name = ["enabled"], havingValue = "true")
    fun notificationInboxRetention(
        notificationInboxRepository: NotificationInboxRepository,
        properties: NotificationRetentionProperties,
        timeProvider: ObjectProvider<TimeProvider>,
    ): NotificationInboxRetention =
        NotificationInboxRetention(notificationInboxRepository, properties, timeProvider.getIfAvailable { TimeProvider.systemUtc() })

    /**
     * `interval` 마다 보관 정리를 돈다. `scheduler` 모듈의 `skeletonTaskScheduler` 가 없으면 경고만 남기고 돌지 않는다(앱이 [NotificationInboxRetention.run] 을 직접 부를 수 있다).
     * 프로젝트 모드면 서비스 중인 프로젝트마다 그 프로젝트 문맥 안에서 지운다. 정리가 실패해도 다음 주기에 다시 돈다.
     */
    @Bean
    @ConditionalOnProperty(prefix = "skeleton.notification.retention", name = ["enabled"], havingValue = "true")
    @ConditionalOnMissingBean(name = ["notificationInboxRetentionSchedule"])
    fun notificationInboxRetentionSchedule(
        retention: NotificationInboxRetention,
        properties: NotificationRetentionProperties,
        @Qualifier("skeletonTaskScheduler") schedulers: ObjectProvider<TaskScheduler>,
        projects: ObjectProvider<ProjectRegistry>,
    ): SmartInitializingSingleton = SmartInitializingSingleton {
        val log = LoggerFactory.getLogger(NotificationInboxRetention::class.java)
        val scheduler = schedulers.getIfAvailable()
        if (scheduler == null) {
            log.warn("notification retention is on but there is no skeletonTaskScheduler bean (add the scheduler module) - old inbox rows are only removed when the app calls NotificationInboxRetention.run")
        } else {
            scheduler.scheduleWithFixedDelay(
                {
                    try {
                        val registry = projects.getIfAvailable()
                        if (registry == null) {
                            retention.run()
                        } else {
                            registry.forEachProject { project ->
                                try {
                                    retention.run()
                                } catch (e: Exception) {
                                    log.warn("notification retention failed for project '{}': {}", project.id, e.toString())
                                }
                            }
                        }
                    } catch (e: Exception) {
                        log.warn("notification retention failed: {}", e.toString())
                    }
                },
                Instant.now().plus(properties.interval),
                properties.interval,
            )
        }
    }
}

/** [NotificationAutoConfiguration.legacyAdvertisingKeysGuard] 의 표지 - 검사는 빈을 만들 때 끝난다 */
object LegacyAdvertisingKeysGuard
