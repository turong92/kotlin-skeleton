package dev.sumin.skeleton.dashboard.jdbc

import dev.sumin.skeleton.dashboard.DashboardTarget
import dev.sumin.skeleton.dashboard.DashboardTargetStore
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

/** `dashboard_targets` — 타일마다 한 줄. 저장은 [JdbcDashboardLayoutStore] 와 같은 두 문장(없으면 넣고, 덮어쓰기) */
class JdbcDashboardTargetStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val tx: TransactionTemplate,
    private val dialect: SqlDialect,
) : DashboardTargetStore {
    private val columns = listOf("metric_key", "per_day", "currency", "updated_by", "updated_at")
    private val insertIgnore = dialect.insertIgnore("dashboard_targets", columns, listOf("metric_key"))

    override fun all(): List<DashboardTarget> =
        jdbc.query("select metric_key, per_day, currency, updated_by, updated_at from dashboard_targets order by metric_key", emptyMap<String, Any>()) { rs, _ ->
            DashboardTarget(rs.getString("metric_key"), rs.getLong("per_day"), rs.getString("currency"), rs.getString("updated_by"), dialect.readInstant(rs, "updated_at")!!)
        }

    override fun save(target: DashboardTarget) {
        val params = mapOf(
            "metric_key" to target.metricKey,
            "per_day" to target.perDay,
            "currency" to target.currency,
            "updated_by" to target.updatedBy,
            "updated_at" to dialect.instantParam(target.updatedAt),
        )
        tx.executeWithoutResult {
            jdbc.update(insertIgnore, params)
            jdbc.update(
                "update dashboard_targets set per_day = :per_day, currency = :currency, updated_by = :updated_by, updated_at = :updated_at where metric_key = :metric_key",
                params,
            )
        }
    }

    override fun delete(metricKey: String) {
        jdbc.update("delete from dashboard_targets where metric_key = :key", mapOf("key" to metricKey))
    }
}
