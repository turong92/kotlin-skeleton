package dev.sumin.skeleton.dashboard.web

import dev.sumin.skeleton.common.dashboard.DashboardAmount
import dev.sumin.skeleton.common.dashboard.DashboardFreshness
import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardResult
import dev.sumin.skeleton.common.dashboard.DashboardRow
import dev.sumin.skeleton.common.dashboard.DashboardUnit
import dev.sumin.skeleton.common.dashboard.DashboardWaterfallStep
import java.time.Instant

// 계약 C1 (docs/dashboard-http-contract.md) — 필드 이름이 곧 프런트 `@skeleton/dashboard` 의 타입이다

data class DashboardRangeResponse(val from: String, val to: String, val zone: String, val interval: DashboardInterval)

data class DashboardPreviousResponse(val from: String, val to: String)

data class DashboardFreshnessResponse(val kind: DashboardFreshness.Kind, val asOf: Instant?)

data class DashboardPointResponse(val at: Instant, val value: Long)

data class DashboardMetricResponse(
    val key: String,
    val label: String,
    val unit: DashboardUnit,
    val source: String,
    val status: DashboardResult.Status,
    val freshness: DashboardFreshnessResponse?,
    /** 돈이 아니면 원소 하나(`currency: null`), 돈이면 통화마다 하나 (설정 통화가 먼저, 나머지는 금액이 큰 순). 숫자가 없으면(`status` ≠ OK) 빈 목록 */
    val value: List<DashboardAmount>,
    val previousValue: List<DashboardAmount>?,
    val series: List<DashboardPointResponse>,
    val previousSeries: List<DashboardPointResponse>?,
    val link: String?,
    /** 이 기간의 목표. 목표가 없거나 돈 타일의 첫 통화와 목표 통화가 다르면 null */
    val target: DashboardTargetResponse? = null,
    /** 목표를 둘 수 있는 타일인가(= 기여의 `additive`) */
    val canSetTarget: Boolean = false,
    /** 요일 × 시간 히트맵(`GET /heatmap/{key}`)을 열 수 있는 타일인가(= 기여의 `hourly`) */
    val hourly: Boolean = false,
)

/**
 * `GET /heatmap/{metricKey}` — [totals] · [hours] 는 7 × 24(행 0 = 월요일, 열 = [zone] 의 시). [hours] 는 그 칸에 든 시간 칸 수 — 화면은 칸 평균 = totals ÷ hours 로 칠하고 0 이면 빈 칸.
 * [status] 가 OK 가 아니면 두 표 모두 0
 */
data class DashboardHeatmapResponse(
    val metric: String,
    val zone: String,
    val status: DashboardResult.Status,
    val freshness: DashboardFreshnessResponse?,
    val totals: List<List<Long>>,
    val hours: List<List<Int>>,
)

/** [value] = 하루 목표 × 기간 일수. [series] 는 칸마다 하루 목표 × 그 칸의 날짜 수, 하루 범위(시간 간격)는 null */
data class DashboardTargetResponse(val perDay: Long, val value: DashboardAmount, val series: List<DashboardPointResponse>?)

/** `GET /targets` 한 줄 · `PUT` 의 응답 */
data class DashboardTargetItemResponse(val metricKey: String, val perDay: Long, val currency: String?, val updatedBy: String, val updatedAt: Instant)

data class DashboardRankingResponse(
    val key: String,
    val group: String,
    val label: String,
    val source: String,
    val status: DashboardResult.Status,
    val freshness: DashboardFreshnessResponse?,
    val columns: List<String>,
    val rows: List<DashboardRow>,
)

data class DashboardFunnelStepResponse(val key: String, val label: String, val reached: Long, val rate: Double)

data class DashboardFunnelReferenceResponse(val key: String, val label: String, val value: Long, val rate: Double)

/** `status` — `OK` · `TOO_LARGE`(묶음이 상한을 넘었다, `steps` 는 비어 있다 — 기간을 줄인다) · `ERROR`(계산이 실패했다, `steps` 는 비어 있다) */
data class DashboardFunnelResponse(val status: String, val steps: List<DashboardFunnelStepResponse>, val reference: DashboardFunnelReferenceResponse?)

/** 매출 계단 한 통화 — `steps` 는 기여 그대로(`kind`: START · DELTA · SUBTOTAL · TOTAL, `parts` 는 TOTAL 의 겹) */
data class DashboardWaterfallCurrencyResponse(val currency: String, val steps: List<DashboardWaterfallStep>)

/** `status` 가 `ERROR` 면 `currencies` 는 비어 있다. 통화 순서: 설정 통화 먼저, 그다음 순매출(절댓값)이 큰 순 */
data class DashboardWaterfallResponse(
    val key: String,
    val label: String,
    val link: String?,
    val status: DashboardResult.Status,
    val freshness: DashboardFreshnessResponse?,
    val currencies: List<DashboardWaterfallCurrencyResponse>,
)

data class DashboardOverviewResponse(
    val range: DashboardRangeResponse,
    val previous: DashboardPreviousResponse?,
    val metrics: List<DashboardMetricResponse>,
    val rankings: List<DashboardRankingResponse>,
    val funnel: DashboardFunnelResponse?,
    /** 매출 계단 기여 빈이 없으면 `null` */
    val waterfall: DashboardWaterfallResponse?,
    /** 유입 흐름도 — 퍼널이 없거나 묶음을 칸으로 나누는 빈(가입 출처, 스위치가 꺼지면 없다)이 없으면 `null` */
    val flow: DashboardFlowResponse?,
)

/** 흐름도 노드. `column` 은 [DashboardFlowResponse.columns] 의 하나(`source` · `reached`), `id` 는 `source:<값>` · `source:(other)` · `source:(unknown)` · `reached:<단계 키>` */
data class DashboardFlowNodeResponse(val id: String, val column: String, val label: String)

/** 띠 — `from`(출처) → `to`(가장 멀리 간 단계) 사람 수. 0 인 띠는 없다 */
data class DashboardFlowLinkResponse(val from: String, val to: String, val value: Long)

/**
 * `status` — `OK` · `TOO_LARGE`(퍼널 묶음 상한, 노드 · 띠는 비어 있다) · `ERROR`. 한 사람은 띠 하나 — 띠 합 = 퍼널 첫 단계 수.
 * 노드 순서: 출처는 사람 많은 순(상위 6) → `(other)` → `(unknown)`, 단계는 묶음(가입만) → 퍼널 `order` 순(계정 id 를 주지 않는 단계는 빠진다).
 */
data class DashboardFlowResponse(
    val status: String,
    val columns: List<String>,
    val nodes: List<DashboardFlowNodeResponse>,
    val links: List<DashboardFlowLinkResponse>,
)
