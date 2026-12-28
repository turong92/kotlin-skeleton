package dev.sumin.skeleton.payment.jdbc

import dev.sumin.skeleton.common.account.TestAccountFilter
import dev.sumin.skeleton.common.dashboard.DashboardWaterfall
import dev.sumin.skeleton.payment.PaymentFeeSources
import dev.sumin.skeleton.payment.PaymentGateway
import dev.sumin.skeleton.payment.PaymentProviderRouter
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import javax.sql.DataSource
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate

/** 대시보드(`dashboard` 모듈)가 클래스패스에 있을 때만 순매출 · 결제 건수 타일, 매출 계단, 퍼널 단계를 기여한다 — `dashboard` 를 컴파일에 끌어오지 않으려고 클래스 이름으로 조건을 건다 */
@AutoConfiguration(after = [DataSourceAutoConfiguration::class])
@ConditionalOnClass(NamedParameterJdbcTemplate::class, name = ["dev.sumin.skeleton.dashboard.DashboardAutoConfiguration"])
@ConditionalOnBean(DataSource::class)
class PaymentDashboardAutoConfiguration {
    /** 지금 끼워 둔 결제사 키의 모드 — 부를 때마다 요청의 프로젝트 라우터에서 읽는다 */
    @Bean
    @ConditionalOnMissingBean
    fun currentModeOrders(router: ObjectProvider<PaymentProviderRouter>): CurrentModeOrders =
        CurrentModeOrders { router.getIfAvailable()?.gateways(PaymentGateway::class)?.map { it.providerId to it.mode.name }.orEmpty() }

    @Bean
    @ConditionalOnMissingBean(name = ["paymentNetRevenueMetric"])
    fun paymentNetRevenueMetric(dataSource: DataSource, dialect: SqlDialect, orders: CurrentModeOrders, filter: ObjectProvider<TestAccountFilter>): NetRevenueMetric =
        NetRevenueMetric(NamedParameterJdbcTemplate(dataSource), dialect, orders, filter.getIfAvailable { TestAccountFilter.NONE })

    @Bean
    @ConditionalOnMissingBean(name = ["paymentPaidCountMetric"])
    fun paymentPaidCountMetric(dataSource: DataSource, dialect: SqlDialect, orders: CurrentModeOrders, filter: ObjectProvider<TestAccountFilter>): PaidCountMetric =
        PaidCountMetric(NamedParameterJdbcTemplate(dataSource), dialect, orders, filter.getIfAvailable { TestAccountFilter.NONE })

    /** 매출 계단 — 앱이 [DashboardWaterfall] 빈을 두면 물러난다. 수수료를 알려 주는 결제사는 장부의 [PaymentFeeSources](없으면 아무도 — 전부 「알려 주지 않는 결제사」) */
    @Bean
    @ConditionalOnMissingBean(DashboardWaterfall::class)
    fun paymentRevenueBridge(
        dataSource: DataSource,
        dialect: SqlDialect,
        orders: CurrentModeOrders,
        filter: ObjectProvider<TestAccountFilter>,
        feeSources: ObjectProvider<PaymentFeeSources>,
    ): PaymentRevenueBridge =
        PaymentRevenueBridge(NamedParameterJdbcTemplate(dataSource), dialect, orders, filter.getIfAvailable { TestAccountFilter.NONE }) {
            feeSources.getIfAvailable()?.providerIds.orEmpty()
        }

    @Bean
    @ConditionalOnMissingBean(name = ["paymentPaidStep"])
    fun paymentPaidStep(dataSource: DataSource, orders: CurrentModeOrders): PaidStep = PaidStep(NamedParameterJdbcTemplate(dataSource), orders)
}
