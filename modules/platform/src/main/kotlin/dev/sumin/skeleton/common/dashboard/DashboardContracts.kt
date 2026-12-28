package dev.sumin.skeleton.common.dashboard

import java.time.Instant
import java.time.ZoneId

// 관리자 대시보드가 모으는 카드의 기여 계약 — 타입만 있고 빈은 없다.
// `account-jdbc` · `payment-jdbc` 같은 모듈이 `dashboard` 를 컴파일에 끌어오지 않고 카드를 기여하려고 platform 에 둔다 (authz 의 PermissionDeclaration 과 같은 이유).
// 기여하는 쪽은 자기 AutoConfiguration 을 `@ConditionalOnClass(name = ["…dashboard…"])` 로 등록한다 — 대시보드를 안 붙인 앱에는 아무것도 생기지 않는다.

/** 조회 기간 `[from, to)`. [zone] 은 대시보드 시간대 — 일 · 주 간격을 어느 날 경계로 끊을지 */
data class DashboardRange(val from: Instant, val to: Instant, val zone: ZoneId)

enum class DashboardInterval { HOUR, DAY, WEEK }

enum class DashboardUnit { PEOPLE, COUNT, MONEY, PERCENT }

/** 돈이 아닌 지표는 [currency] 가 null. [amount] 는 통화 최소 단위(원 · 센트 …)의 정수 */
data class DashboardAmount(val amount: Long, val currency: String? = null)

data class DashboardPoint(val at: Instant, val value: Long)

data class DashboardRow(val label: String, val values: List<Long>)

/** [asOf] — LIVE: 계산한 시각, CACHED: 외부에서 가져온 시각, DAILY: 적재한 시각 */
data class DashboardFreshness(val kind: Kind, val asOf: Instant?) {
    enum class Kind { LIVE, CACHED, DAILY }
}

/** 기여가 돌려주는 포장. 키가 없거나 외부 호출이 실패해도 예외 대신 [status] 로 말한다 — 화면 전체를 500 으로 만들지 않는다 */
data class DashboardResult<T>(val status: Status, val data: T? = null, val freshness: DashboardFreshness? = null) {
    enum class Status { OK, NOT_CONNECTED, NO_HISTORY, ERROR }
}

/** 숫자 타일 하나 */
interface DashboardMetric {
    val key: String
    val label: String
    val unit: DashboardUnit
    val source: String
    val order: Int
    val link: String? get() = null

    /** false 면 직전 기간을 계산하지 않는다 (예: 활성 이용자 — 지난 기간 값이 덮어쓰여 적게 나온다) */
    val comparable: Boolean get() = true

    /**
     * 칸 값의 합이 기간 값인가(방문 · 건수 · 매출처럼 더해지는 숫자). true 면 「하루 목표 × 기간 일수」 목표를 둘 수 있다.
     * 서로 다른 사람 수(활성 이용자 …)는 날마다 더하면 겹쳐 세므로 false
     */
    val additive: Boolean get() = false

    /**
     * 지난 날도 시간 칸이 진짜 시각인가(가입 · 결제 건수 · 쿠폰 사용처럼 사건 시각이 찍힌 숫자). true 면 요일 × 시간 히트맵에 나온다 — `series(range, HOUR)` 를 그 범위 전체로 부른다.
     * 하루 단위로만 남는 숫자(활성 이용자 …)는 false. 돈 타일은 켤 수 없다(환불이 음수 칸을 만든다 — 켜면 기동이 실패한다)
     */
    val hourly: Boolean get() = false

    fun value(range: DashboardRange): DashboardResult<List<DashboardAmount>>

    /**
     * 그래프 점들. 돈 타일([unit] 이 `MONEY`)은 [currency] 한 통화의 점만 — 조립기가 타일 첫 통화(`value[0].currency`)를 정해 이번 · 직전 기간에 같이 넘긴다.
     * 돈이 아니면 [currency] 는 null. 칸마다 질의하지 않는다: 범위를 한 번 읽어 [DashboardBuckets] 로 칸에 나눈다
     */
    fun series(range: DashboardRange, interval: DashboardInterval, currency: String? = null): DashboardResult<List<DashboardPoint>>
}

/** 순위 카드의 탭 하나. [group] 은 카드 묶음(`traffic` · `pages` · `geo` · `app`) */
interface DashboardRanking {
    val key: String
    val group: String
    val label: String
    val columns: List<String>
    val source: String
    val order: Int

    fun top(range: DashboardRange, limit: Int): DashboardResult<List<DashboardRow>>
}

/** 퍼널의 묶음에 든 한 사람. 메모리에서만 넘기고 저장하지 않는다 */
data class DashboardCohortMember(val accountId: String, val joinedAt: Instant)

/** 퍼널의 첫 단계 — 기간 안에 들어온 사람의 묶음을 정한다 */
interface DashboardCohortSource {
    val key: String
    val label: String

    /** 기간 안에 들어온 사람, **많아야 [limit] + 1 명** — 호출자가 [limit] 를 넘었는지 알 수 있을 만큼만 읽는다 (퍼널은 묶음 상한을 넘으면 계산하지 않는다) */
    fun members(range: DashboardRange, limit: Int): List<DashboardCohortMember>
}

/** 묶음 중 이 단계에 닿은 사람 수. 구현은 계정 id 를 1000 개씩 끊어 IN 질의한다 */
interface DashboardFunnelStep {
    val key: String
    val label: String
    val order: Int

    fun reached(cohort: List<DashboardCohortMember>): Long

    /**
     * 묶음 중 이 단계에 닿은 계정 id — 유입 흐름도가 「가장 멀리 간 단계」를 정하려고 부른다. 크기는 [reached] 와 같아야 한다.
     * 메모리에서만 쓰고 저장하지 않는다. null(기본)이면 이 단계는 흐름도에서 빠진다(퍼널에는 그대로 있다).
     */
    fun reachedAccounts(cohort: List<DashboardCohortMember>): Set<String>? = null
}

/**
 * 퍼널 묶음의 사람을 칸(예: 가입 출처)으로 나눈다 — 유입 흐름도의 왼쪽 열. 빈 하나, 없으면 흐름도 카드가 없다.
 * [segmentOf] 는 계정 id → 칸 값. 맵에 없는 계정은 「모름」으로 센다. 메모리에서만 쓰고 저장하지 않는다.
 */
interface DashboardCohortSegments {
    val key: String
    val label: String

    fun segmentOf(cohort: List<DashboardCohortMember>): Map<String, String>
}

/**
 * 계단 막대(워터폴) 카드 — 빈 하나(퍼널처럼). 앱이 이 꼴의 빈을 두면 기여 모듈(`payment-jdbc` 의 매출 계단)이 물러난다.
 * 통화마다 따로 계단을 돌려준다(환율 변환 없이 합치지 않는다). 통화 순서는 조립기가 타일과 같이 정한다.
 */
interface DashboardWaterfall {
    val key: String
    val label: String
    val link: String? get() = null

    fun steps(range: DashboardRange): DashboardResult<List<DashboardWaterfallCurrency>>
}

data class DashboardWaterfallCurrency(val currency: String, val steps: List<DashboardWaterfallStep>)

/**
 * 계단 하나. [kind] — `START`: 바닥부터 · `DELTA`: 앞 막대 끝에서 [amount] 만큼(음수면 아래로) · `SUBTOTAL` · `TOTAL`: 바닥부터 [amount].
 * [parts] 는 합계 막대의 겹(예: 정산 확정 · 수수료 아직 모름 · 수수료를 안 주는 결제사) — 있으면 합이 [amount] 다.
 */
data class DashboardWaterfallStep(val key: String, val label: String, val amount: Long, val kind: Kind, val parts: List<DashboardWaterfallPart>? = null) {
    enum class Kind { START, DELTA, SUBTOTAL, TOTAL }
}

data class DashboardWaterfallPart(val key: String, val label: String, val amount: Long)

/**
 * 같은 사람 묶음 퍼널. 앱이 이 빈을 두면 `dashboard` 가 모으는 기본 퍼널(묶음 하나 + 단계 빈들)이 물러난다.
 * [referenceMetricKey] 는 묶음 앞에 참고 숫자로 붙일 타일(익명 방문 — 묶음에 못 넣는다), null 이면 붙이지 않는다
 */
class DashboardFunnel(
    val cohort: DashboardCohortSource,
    val steps: List<DashboardFunnelStep>,
    val referenceMetricKey: String? = "cloudflare.visits",
)
