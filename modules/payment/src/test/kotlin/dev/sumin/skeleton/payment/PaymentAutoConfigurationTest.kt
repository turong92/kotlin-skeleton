@file:Suppress("DEPRECATION") // 폐기 예정 PaymentService 의 등록 · 경고를 확인한다

package dev.sumin.skeleton.payment

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class PaymentAutoConfigurationTest {
    private val contextRunner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(PaymentAutoConfiguration::class.java))

    @Test
    fun `creates router and service when providers are present`() {
        contextRunner
            .withBean(PaymentProvider::class.java, Supplier { StubPaymentProvider("stripe") })
            .withPropertyValues("skeleton.payment.default-provider=stripe")
            .run { context ->
                assertEquals(1, context.getBeansOfType(PaymentProviderRouter::class.java).size)
                assertEquals(1, context.getBeansOfType(PaymentService::class.java).size)
            }
    }

    /** 장부(PaymentOrders)가 있는 조립에서 보호 없는 PaymentService 를 부르면 첫 호출에만 경고 한 줄 — 동작은 그대로. */
    @Test
    fun `calling PaymentService where the ledger is assembled warns once`(): Unit {
        contextRunner
            .withBean(PaymentProvider::class.java, Supplier { ConfirmingProvider("stripe") })
            .withBean(PaymentOrders::class.java, Supplier { PaymentLedgerKit().orders })
            .withPropertyValues("skeleton.payment.default-provider=stripe")
            .run { context ->
                val appender = ListAppender<ILoggingEvent>().also { it.start() }
                val logger = LoggerFactory.getLogger(PaymentService::class.java) as Logger
                logger.addAppender(appender)
                try {
                    val service = context.getBean(PaymentService::class.java)
                    repeat(2) { i ->
                        val result = service.confirm(PaymentConfirmRequest("pay_$i", PaymentAmount(1_000, "USD"), idempotencyKey = IdempotencyKey("idem-$i")))
                        assertEquals(PaymentOperationStatus.CONFIRMED, result.status)
                    }
                    assertEquals(1, appender.list.count { it.level == Level.WARN })
                } finally {
                    logger.detachAppender(appender)
                }
            }
    }

    private class ConfirmingProvider(override val providerId: String) : PaymentProvider {
        override fun confirm(request: PaymentConfirmRequest): PaymentOperationResult =
            PaymentOperationResult(providerId, request.providerPaymentId, PaymentOperationStatus.CONFIRMED, request.amount, ProviderTrace(providerId))

        override fun cancel(request: PaymentCancelRequest): PaymentOperationResult = throw UnsupportedOperationException()

        override fun refund(request: PaymentRefundRequest): PaymentOperationResult = throw UnsupportedOperationException()
    }

    private class StubPaymentProvider(
        override val providerId: String,
    ) : PaymentProvider {
        override fun confirm(request: PaymentConfirmRequest): PaymentOperationResult =
            throw UnsupportedOperationException()

        override fun cancel(request: PaymentCancelRequest): PaymentOperationResult =
            throw UnsupportedOperationException()

        override fun refund(request: PaymentRefundRequest): PaymentOperationResult =
            throw UnsupportedOperationException()
    }
}
