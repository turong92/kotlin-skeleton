package dev.sumin.skeleton.dashboard

import dev.sumin.skeleton.common.dashboard.DashboardAmount
import dev.sumin.skeleton.common.dashboard.DashboardBuckets
import dev.sumin.skeleton.common.dashboard.DashboardInterval
import dev.sumin.skeleton.common.dashboard.DashboardMetric
import dev.sumin.skeleton.common.dashboard.DashboardUnit
import dev.sumin.skeleton.dashboard.web.DashboardPointResponse
import dev.sumin.skeleton.dashboard.web.DashboardTargetResponse
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.slf4j.LoggerFactory

/**
 * 타일 목표 읽기 · 쓰기. 저장은 [DashboardTargetStore](`dashboard-jdbc`) — 없으면 `DASHBOARD.TARGETS_UNAVAILABLE`(404)이고 타일에 목표가 없다.
 * 쓰기는 검증한다(`DASHBOARD.TARGET_INVALID`, 400): 없는 타일 · 더해지지 않는 타일(`additive=false`) · 돈인데 통화 없음 · 돈이 아닌데 통화 있음 · `perDay ≤ 0` · `perDay × 366` 이 Long 을 넘음.
 * 개요가 읽는 목표는 [cache] 에 담고, 넣거나 지우면 바로 버린다.
 */
class DashboardTargets(
    private val store: () -> DashboardTargetStore?,
    private val metrics: () -> List<DashboardMetric>,
    private val cache: DashboardCache,
    private val now: () -> Instant,
) {
    fun list(): List<DashboardTarget> = requireStore().all()

    /** 저장소가 있어 목표를 넣을 수 있는지 — 없으면 타일에 「목표」 단추가 없다 */
    fun available(): Boolean = store() != null

    fun save(metricKey: String, perDay: Long?, currency: String?, updatedBy: String): DashboardTarget {
        val target = requireStore()
        val metric = metrics().firstOrNull { it.key == metricKey } ?: throw invalid("unknown tile")
        if (!metric.additive) throw invalid("this tile does not add up over days")
        val money = metric.unit == DashboardUnit.MONEY
        if (money && (currency == null || !CURRENCY.matches(currency))) throw invalid("a money tile needs a three letter currency")
        if (!money && currency != null) throw invalid("only a money tile takes a currency")
        if (perDay == null || perDay <= 0) throw invalid("perDay must be above zero")
        if (perDay > Long.MAX_VALUE / MAX_DAYS) throw invalid("perDay is too large")
        val saved = DashboardTarget(metricKey, perDay, currency, updatedBy, now())
        target.save(saved)
        cache.evict(CACHE_KEY)
        return saved
    }

    fun delete(metricKey: String) {
        requireStore().delete(metricKey)
        cache.evict(CACHE_KEY)
    }

    /** 개요용 — 타일 키 → 목표. 저장소가 없거나 읽기가 실패하면 빈 표(개요는 목표 없이 돈다) */
    fun current(): Map<String, DashboardTarget> {
        val target = store() ?: return emptyMap()
        return cache.get(CACHE_KEY, cacheable = { it != null }) {
            try {
                target.all().associateBy { it.metricKey }
            } catch (e: Exception) {
                log.warn("Dashboard targets read failed: {}", e.javaClass.simpleName)
                null
            }
        }.value.orEmpty()
    }

    private fun requireStore() = store() ?: throw DashboardException(DashboardErrorCode.TARGETS_UNAVAILABLE, "No dashboard target store (add dashboard-jdbc)")

    private fun invalid(detail: String) = DashboardException(DashboardErrorCode.TARGET_INVALID, "Invalid target: $detail")

    companion object {
        private const val CACHE_KEY = "targets"
        private const val MAX_DAYS = 366L
        private val CURRENCY = Regex("[A-Z]{3}")
        private val log = LoggerFactory.getLogger(DashboardTargets::class.java)

        /**
         * 기간 목표 = 하루 목표 × 기간 일수, 칸 목표 = 하루 목표 × 그 칸의 날짜 수(주 간격의 잘린 마지막 칸도 맞다). 시간 간격(하루 범위)은 칸 목표가 없다.
         * [currency] 는 타일의 첫 통화(돈이 아니면 null) — 목표 통화와 다르면 목표를 싣지 않는다
         */
        fun periodTarget(target: DashboardTarget, period: DashboardPeriod, currency: String?): DashboardTargetResponse? {
            if (target.currency != currency) return null
            val days = ChronoUnit.DAYS.between(period.fromDate, period.toDate) + 1
            val series = if (period.interval == DashboardInterval.HOUR) {
                null
            } else {
                DashboardBuckets.of(period.range, period.interval).map { bucket ->
                    val bucketDays = ChronoUnit.DAYS.between(bucket.from.atZone(period.zone).toLocalDate(), bucket.to.atZone(period.zone).toLocalDate())
                    DashboardPointResponse(bucket.from, target.perDay * bucketDays)
                }
            }
            return DashboardTargetResponse(target.perDay, DashboardAmount(target.perDay * days, currency), series)
        }
    }
}
