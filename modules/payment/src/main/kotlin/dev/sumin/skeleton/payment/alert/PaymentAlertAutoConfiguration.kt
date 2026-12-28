package dev.sumin.skeleton.payment.alert

import dev.sumin.skeleton.alert.AlertKind
import dev.sumin.skeleton.alert.AlertSeverity
import dev.sumin.skeleton.alert.OwnerAlerts
import dev.sumin.skeleton.payment.PaymentChargebackAlert
import dev.sumin.skeleton.payment.PaymentLedgerAutoConfiguration
import dev.sumin.skeleton.payment.PaymentLedgerStore
import dev.sumin.skeleton.payment.PaymentMismatchOutcome
import dev.sumin.skeleton.payment.PaymentProviderCredentialAlert
import dev.sumin.skeleton.payment.PaymentProviderMismatchAlert
import dev.sumin.skeleton.payment.PaymentReviewNotifier
import dev.sumin.skeleton.payment.PaymentReviewReason
import dev.sumin.skeleton.payment.PaymentSettlementAlert
import java.time.Duration
import java.time.LocalDate
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

/** 주문 한 줄에 사람이 봐야 하는 표시가 찍혔다(`review_reason`). 키는 주문 id — 같은 주문은 같은 건으로 접힌다. */
enum class PaymentAlertKind(
    override val severity: AlertSeverity,
    override val title: String,
    override val minInterval: Duration = Duration.ZERO,
) : AlertKind {
    PAYMENT_REVIEW_NEEDED(AlertSeverity.ERROR, "A payment order needs a person to review it"),

    /** 결제사가 우리 키를 받아들이지 않았다 — 키 폐기 · 오타. 키는 결제사 id, 한 시간에 한 번으로 접는다(모든 결제가 거절되는 동안 결제마다 울리지 않게). */
    PAYMENT_PROVIDER_CREDENTIALS_REJECTED(AlertSeverity.ERROR, "The payment provider rejected our credentials", Duration.ofHours(1)),

    /** 다른 주문 · 다른 금액의 결제가 이 주문의 승인으로 받아졌고 곧바로 전액 취소했다 - 알아 두면 되는 일이다. 키는 주문 id. */
    PAYMENT_MISMATCH_CANCELLED(AlertSeverity.WARN, "A payment applied for another order or amount was cancelled automatically"),

    /** 위와 같은데 결제사가 취소를 아직 끝내지 못했다(`CancelNotComplete` - 곧 자동으로 다시 처리한다고 한다) - 알아 두고 조회가 맞추는 것을 본다. 키는 주문 id. */
    PAYMENT_MISMATCH_CANCEL_PENDING(AlertSeverity.WARN, "A payment applied for another order or amount is still being cancelled"),

    /** 위와 같은데 취소가 되지 않았다 - 돈이 결제사에 걸려 있다. 사람이 풀어야 한다. 키는 주문 id. */
    PAYMENT_MISMATCH_CANCEL_FAILED(AlertSeverity.ERROR, "A payment applied for another order or amount could not be cancelled"),

    /** 구매자가 카드사에 이의를 제기해(차지백) 결제사가 돈을 가져갔다 - 장부에는 환불 줄로 들어갔다. 사람이 대응한다. 키는 주문 id. */
    PAYMENT_CHARGEBACK(AlertSeverity.ERROR, "A buyer disputed a payment (chargeback)"),

    /** 분쟁에서 이겨 가져갔던 돈이 돌아왔다 - 환불 줄이 되돌려졌다. 지급 · 구독은 자동으로 되살리지 않는다. 키는 주문 id. */
    PAYMENT_CHARGEBACK_REVERSED(AlertSeverity.WARN, "A chargeback was won and the money came back"),

    /** 그날의 결제사 정산 내역과 장부가 맞지 않는다 — 줄은 로그와 정산 기록에 있다. 키는 `결제사:날짜`, 날짜당 한 건. */
    PAYMENT_SETTLEMENT_MISMATCH(AlertSeverity.ERROR, "The payment provider's settlement does not match the ledger"),

    /** 그날의 정산 내역을 끝내 읽지 못해 대사가 없다(재시도 상한 · 호출 상한). 키는 `결제사:날짜`. */
    PAYMENT_SETTLEMENT_RECONCILE_FAILED(AlertSeverity.WARN, "The payment provider's settlement could not be read for reconciliation"),
}

/** 결제사 id · 날짜(키) · 줄 수만 싣는다 — 금액 · 계정 · 결제 키는 경보 채널에 흘러가지 않는다(로그에 있다). 바로 낸다(일어난 사실이다). */
class OwnerAlertsPaymentSettlementAlert(private val alerts: OwnerAlerts) : PaymentSettlementAlert {
    override fun mismatched(providerId: String, date: LocalDate, count: Int) {
        alerts.emit(PaymentAlertKind.PAYMENT_SETTLEMENT_MISMATCH, key = "$providerId:$date", detail = "$count lines", immediate = true)
    }

    override fun failed(providerId: String, date: LocalDate) {
        alerts.emit(PaymentAlertKind.PAYMENT_SETTLEMENT_RECONCILE_FAILED, key = "$providerId:$date", immediate = true)
    }
}

/** 주인 경보로 내보낸다. **주문 id 말고는 아무 값도 싣지 않는다** — 금액 · 계정 · 검토 이유 문구가 경보 채널에 흘러가지 않게(이유는 줄에 있다). */
class OwnerAlertsPaymentReviewNotifier(private val alerts: OwnerAlerts) : PaymentReviewNotifier {
    override fun flagged(orderId: String, reason: PaymentReviewReason) {
        alerts.emit(PaymentAlertKind.PAYMENT_REVIEW_NEEDED, key = orderId)
    }
}

/** 주문 id 만 싣는다. */
class OwnerAlertsPaymentChargebackAlert(private val alerts: OwnerAlerts) : PaymentChargebackAlert {
    override fun chargeback(orderId: String) {
        alerts.emit(PaymentAlertKind.PAYMENT_CHARGEBACK, key = orderId)
    }

    override fun reversed(orderId: String) {
        alerts.emit(PaymentAlertKind.PAYMENT_CHARGEBACK_REVERSED, key = orderId)
    }
}

/** 결제사 id 만 싣는다 — 키 값 · 응답 문구는 경보 채널에 흘러가지 않는다. 트랜잭션 커밋과 무관하게 바로 낸다(일어난 사실이다). */
class OwnerAlertsPaymentProviderCredentialAlert(private val alerts: OwnerAlerts) : PaymentProviderCredentialAlert {
    override fun rejected(providerId: String) {
        alerts.emit(PaymentAlertKind.PAYMENT_PROVIDER_CREDENTIALS_REJECTED, key = providerId, immediate = true)
    }
}

/** 결제사 id · 주문 id 만 싣는다. 바로 낸다(일어난 사실이다). */
class OwnerAlertsPaymentProviderMismatchAlert(private val alerts: OwnerAlerts) : PaymentProviderMismatchAlert {
    override fun applied(providerId: String, orderId: String, outcome: PaymentMismatchOutcome) {
        val kind = when (outcome) {
            PaymentMismatchOutcome.CANCELLED -> PaymentAlertKind.PAYMENT_MISMATCH_CANCELLED
            PaymentMismatchOutcome.IN_PROGRESS -> PaymentAlertKind.PAYMENT_MISMATCH_CANCEL_PENDING
            PaymentMismatchOutcome.FAILED -> PaymentAlertKind.PAYMENT_MISMATCH_CANCEL_FAILED
        }
        alerts.emit(kind, key = orderId, immediate = true)
    }
}

/**
 * `alert` 모듈이 클래스패스에 있고 [OwnerAlerts] 빈이 있을 때만 — [PaymentLedgerAutoConfiguration] 보다 먼저 등록해 그쪽의 기본(경보 없음)을 물린다.
 * 장부([PaymentLedgerStore])가 없으면 이것도 빠진다. `alert` 가 없으면 이 클래스는 읽히지도 않는다(`src/noOptionalTest` 가 증명).
 */
@AutoConfiguration(
    before = [PaymentLedgerAutoConfiguration::class],
    afterName = [
        "dev.sumin.skeleton.alert.AlertAutoConfiguration",
        "dev.sumin.skeleton.payment.jdbc.PaymentJdbcAutoConfiguration",
    ],
)
@ConditionalOnClass(OwnerAlerts::class)
@ConditionalOnBean(PaymentLedgerStore::class)
class PaymentAlertAutoConfiguration {
    @Bean
    @ConditionalOnBean(OwnerAlerts::class)
    @ConditionalOnMissingBean(PaymentReviewNotifier::class)
    fun ownerAlertsPaymentReviewNotifier(alerts: OwnerAlerts): PaymentReviewNotifier = OwnerAlertsPaymentReviewNotifier(alerts)

    @Bean
    @ConditionalOnBean(OwnerAlerts::class)
    @ConditionalOnMissingBean(PaymentChargebackAlert::class)
    fun ownerAlertsPaymentChargebackAlert(alerts: OwnerAlerts): PaymentChargebackAlert = OwnerAlertsPaymentChargebackAlert(alerts)

    @Bean
    @ConditionalOnBean(OwnerAlerts::class)
    @ConditionalOnMissingBean(PaymentProviderCredentialAlert::class)
    fun ownerAlertsPaymentProviderCredentialAlert(alerts: OwnerAlerts): PaymentProviderCredentialAlert = OwnerAlertsPaymentProviderCredentialAlert(alerts)

    @Bean
    @ConditionalOnBean(OwnerAlerts::class)
    @ConditionalOnMissingBean(PaymentProviderMismatchAlert::class)
    fun ownerAlertsPaymentProviderMismatchAlert(alerts: OwnerAlerts): PaymentProviderMismatchAlert = OwnerAlertsPaymentProviderMismatchAlert(alerts)

    @Bean
    @ConditionalOnBean(OwnerAlerts::class)
    @ConditionalOnMissingBean(PaymentSettlementAlert::class)
    fun ownerAlertsPaymentSettlementAlert(alerts: OwnerAlerts): PaymentSettlementAlert = OwnerAlertsPaymentSettlementAlert(alerts)
}
