package dev.sumin.skeleton.dashboard

/**
 * 시험 전용 자리표 — `AccountDashboardAutoConfiguration` 은 이 이름의 클래스가 있을 때만 켜진다(`@ConditionalOnClass(name = …)`).
 * 형제 모듈 `dashboard` 를 시험 의존으로 끌어오지 않고(루트 AGENTS.md: 형제 모듈 testImplementation 금지) 그 조건만 세운다.
 */
class DashboardAutoConfiguration
