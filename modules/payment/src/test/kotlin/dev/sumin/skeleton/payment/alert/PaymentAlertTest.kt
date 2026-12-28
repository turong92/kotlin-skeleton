package dev.sumin.skeleton.payment.alert

import dev.sumin.skeleton.alert.AlertKind
import dev.sumin.skeleton.alert.OwnerAlerts
import dev.sumin.skeleton.payment.PaymentAutoConfiguration
import dev.sumin.skeleton.payment.PaymentLedgerAutoConfiguration
import dev.sumin.skeleton.payment.PaymentMismatchOutcome
import dev.sumin.skeleton.payment.PaymentProviderCredentialAlert
import dev.sumin.skeleton.payment.PaymentProviderMismatchAlert
import dev.sumin.skeleton.payment.PaymentReviewNotifier
import dev.sumin.skeleton.payment.PaymentReviewReason
import dev.sumin.skeleton.payment.PaymentTasks
import dev.sumin.skeleton.payment.testing.InMemoryPaymentLedgerStore
import dev.sumin.skeleton.payment.testing.InMemoryPaymentTasks
import dev.sumin.skeleton.payment.testing.ScriptedGateway
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class PaymentAlertTest {
    private class RecordingAlerts : OwnerAlerts {
        data class Emitted(val kind: AlertKind, val key: String, val detail: String, val immediate: Boolean)

        val emitted = CopyOnWriteArrayList<Emitted>()

        override fun emit(kind: AlertKind, key: String, detail: String, immediate: Boolean) {
            emitted += Emitted(kind, key, detail, immediate)
        }
    }

    private val store = InMemoryPaymentLedgerStore()

    private fun runner(withAlerts: RecordingAlerts?, withStore: Boolean = true): ApplicationContextRunner {
        var runner = ApplicationContextRunner().withBean(ScriptedGateway::class.java, Supplier { ScriptedGateway() })
        if (withStore) {
            runner = runner
                .withBean(InMemoryPaymentLedgerStore::class.java, Supplier { store })
                .withBean(PaymentTasks::class.java, Supplier { InMemoryPaymentTasks(store) })
        }
        if (withAlerts != null) runner = runner.withBean(OwnerAlerts::class.java, Supplier { withAlerts })
        return runner.withConfiguration(
            AutoConfigurations.of(PaymentAutoConfiguration::class.java, PaymentLedgerAutoConfiguration::class.java, PaymentAlertAutoConfiguration::class.java),
        )
    }

    @Test
    fun `a review reason emits PAYMENT_REVIEW_NEEDED keyed by the order id and carrying nothing else`() {
        val alerts = RecordingAlerts()
        runner(alerts).run { context ->
            context.getBean(PaymentReviewNotifier::class.java).flagged("ord_" + "a".repeat(32), PaymentReviewReason.AMOUNT_MISMATCH)
        }

        val emitted = alerts.emitted.single()
        assertEquals("PAYMENT_REVIEW_NEEDED", emitted.kind.name)
        assertEquals("ord_" + "a".repeat(32), emitted.key)
        assertEquals("", emitted.detail, "no amount, no account, no reason text")
    }

    @Test
    fun `a mismatch cancel emits PAYMENT_MISMATCH_CANCELLED or PAYMENT_MISMATCH_CANCEL_FAILED keyed by the order id and carries no value (cancelled, still pending, failed)`() {
        val alerts = RecordingAlerts()
        runner(alerts).run { context ->
            val alert = context.getBean(PaymentProviderMismatchAlert::class.java)
            alert.applied("naverpay", "ord_1", PaymentMismatchOutcome.CANCELLED)
            alert.applied("naverpay", "ord_2", PaymentMismatchOutcome.IN_PROGRESS)
            alert.applied("naverpay", "ord_3", PaymentMismatchOutcome.FAILED)
        }

        assertEquals(listOf("PAYMENT_MISMATCH_CANCELLED" to "ord_1", "PAYMENT_MISMATCH_CANCEL_PENDING" to "ord_2", "PAYMENT_MISMATCH_CANCEL_FAILED" to "ord_3"), alerts.emitted.map { it.kind.name to it.key })
        assertTrue(alerts.emitted.all { it.detail == "" && it.immediate })
    }

    @Test
    fun `a settlement mismatch or a failed settlement read emits one alert keyed by provider and date carrying only the line count`(): Unit {
        val alerts = RecordingAlerts()
        runner(alerts).run { context ->
            val alert = context.getBean(dev.sumin.skeleton.payment.PaymentSettlementAlert::class.java)
            alert.mismatched("toss", java.time.LocalDate.of(2026, 12, 26), 3)
            alert.failed("toss", java.time.LocalDate.of(2026, 12, 27))
        }

        assertEquals(
            listOf("PAYMENT_SETTLEMENT_MISMATCH" to "toss:2026-12-26", "PAYMENT_SETTLEMENT_RECONCILE_FAILED" to "toss:2026-12-27"),
            alerts.emitted.map { it.kind.name to it.key },
        )
        assertEquals(listOf("3 lines", ""), alerts.emitted.map { it.detail })
        assertEquals(listOf("ERROR", "WARN"), alerts.emitted.map { it.kind.severity.name })
    }

    @Test
    fun `a rejected credential emits PAYMENT_PROVIDER_CREDENTIALS_REJECTED keyed by the provider id with a minimum interval and nothing else`() {
        val alerts = RecordingAlerts()
        runner(alerts).run { context ->
            context.getBean(PaymentProviderCredentialAlert::class.java).rejected("toss")
        }

        val emitted = alerts.emitted.single()
        assertEquals("PAYMENT_PROVIDER_CREDENTIALS_REJECTED", emitted.kind.name)
        assertEquals("toss", emitted.key)
        assertEquals("", emitted.detail)
        assertTrue(emitted.kind.minInterval >= java.time.Duration.ofMinutes(30), "a revoked key must not page on every payment")
    }
}
