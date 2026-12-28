package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardMetric
import dev.sumin.skeleton.common.dashboard.DashboardPoint
import dev.sumin.skeleton.common.dashboard.DashboardRange
import dev.sumin.skeleton.common.dashboard.DashboardUnit
import java.time.Instant
import java.time.ZoneId

/** 요일 × 시 칸 — 행 0 = 월요일 · 열 = 대시보드 시간대의 시(0 ~ 23). [hours] 는 그 칸에 든 시간 칸 수(여름시간제로 빠진 시는 0, 겹친 시는 2) */
data class DashboardHeatGrid(val totals: List<List<Long>>, val hours: List<List<Int>>)

/** 히트맵 접기: 시간 칸 점들을 대시보드 시간대의 (요일, 시) 칸에 모은다. 칸 평균(totals ÷ hours)은 화면이 낸다 */
object DashboardHeatmap {
    val EMPTY = DashboardHeatGrid(List(DAYS) { List(HOURS) { 0L } }, List(DAYS) { List(HOURS) { 0 } })

    /** [points] 는 `series(range, HOUR)` 의 점 — 점마다 시간 칸 하나다(`at` = 칸 시작) */
    fun fold(points: List<DashboardPoint>, zone: ZoneId): DashboardHeatGrid {
        val totals = Array(DAYS) { LongArray(HOURS) }
        val hours = Array(DAYS) { IntArray(HOURS) }
        points.forEach { point ->
            val local = point.at.atZone(zone)
            val day = local.dayOfWeek.value - 1
            totals[day][local.hour] += point.value
            hours[day][local.hour]++
        }
        return DashboardHeatGrid(totals.map { it.toList() }, hours.map { it.toList() })
    }

    /** 범위 끝을 지금에서 자른다 — 오지 않은 시간은 세지 않는다. 범위가 아직 시작하지 않았으면 null */
    fun cut(range: DashboardRange, now: Instant): DashboardRange? =
        if (now.isAfter(range.from)) range.copy(to = minOf(range.to, now)) else null

    /** 기동 검사: 돈 타일은 시간별로 켤 수 없다 */
    fun check(metrics: List<DashboardMetric>) {
        metrics.filter { it.hourly && it.unit == DashboardUnit.MONEY }.takeIf { it.isNotEmpty() }?.let { bad ->
            error("Dashboard metrics ${bad.joinToString { it.key }} are money tiles and cannot be hourly (refunds make negative cells)")
        }
    }

    private const val DAYS = 7
    private const val HOURS = 24
}
