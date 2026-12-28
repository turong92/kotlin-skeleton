package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentCancelRequest
import dev.sumin.skeleton.payment.PaymentFailureOutcome
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentRefundRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.assertj.core.api.Assertions.assertThat

class DanalRefundTest {
    private fun refund(amount: Long, expectedRemaining: Long?) =
        PaymentRefundRequest(providerPaymentId = TX, amount = PaymentAmount(amount, "KRW"), reason = "고객 요청", expectedRemaining = expectedRemaining)

    @Test
    fun `the ledger refund is declared lookup-free and has no lookup capability`() {
        val danal = gateway()
        assertTrue(danal.refundsWithoutLookup)
        assertThat(danal).isNotInstanceOf(dev.sumin.skeleton.payment.PaymentLookupGateway::class.java)
    }

    @Test
    fun `a clean SUCCESS is refunded with the amount it asked for and no invented remaining`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/cancel", 200, cancelAnswer("202412081738529164827305", originalTid = TX))

        val result = gateway(danal.baseUrl).refund(refund(3000, 7000))

        assertEquals(PaymentOperationStatus.REFUNDED, result.status)
        assertEquals(TX, result.providerPaymentId)
        assertEquals(PaymentAmount(3000, "KRW"), result.amount)
        assertNull(result.remaining)
        assertEquals("202412081738529164827305", result.providerOperationId)
    }

    @Test
    fun `a SUCCESS without an original transaction id is still read`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/cancel", 200, cancelAnswer("c1", originalTid = null))
        assertEquals(PaymentAmount(3000, "KRW"), gateway(danal.baseUrl).refund(refund(3000, 7000)).amount)
    }

    @Test
    fun `a SUCCESS naming another original transaction is unknown`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/cancel", 200, cancelAnswer("c1", originalTid = "999"))
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).refund(refund(3000, 7000)) })
    }

    @Test
    fun `a refund or a cancel in another currency is not sent`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/cancel", 200, cancelAnswer("c1", originalTid = TX))
        val g = gateway(danal.baseUrl)

        assertFailsWith<IllegalArgumentException> {
            g.refund(PaymentRefundRequest(providerPaymentId = TX, amount = PaymentAmount(300, "USD"), reason = null, expectedRemaining = null))
        }
        assertFailsWith<IllegalArgumentException> { g.cancel(PaymentCancelRequest(providerPaymentId = TX, amount = PaymentAmount(300, "USD"))) }
        assertTrue(danal.requests.isEmpty())
    }

    @Test
    fun `a ledger refund is always a partial cancel with its amount - the ledger cannot tell that no refund came before`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/cancel", 200, answer(transactionId = "c1"))
        val g = gateway(danal.baseUrl)

        g.refund(refund(3000, 7000))
        g.refund(refund(10000, 0))

        for (body in danal.requests.map { it.body }) {
            assertThat(body).contains("\"cancelType\":\"P\"").contains("\"method\":\"CARD\"").contains("\"transactionId\":\"$TX\"").contains("\"merchantId\":\"A010084435\"")
        }
        assertThat(danal.requests[0].body).contains("\"amount\":\"3000\"")
        assertThat(danal.requests[1].body).contains("\"amount\":\"10000\"")
    }

    @Test
    fun `a cancel is a partial cancel of its amount too - without an amount it is not sent`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/cancel", 200, answer(transactionId = "c1"))
        val g = gateway(danal.baseUrl)

        g.cancel(PaymentCancelRequest(providerPaymentId = TX, amount = PaymentAmount(10000, "KRW")))
        assertThat(danal.requests.single().body).contains("\"cancelType\":\"P\"").contains("\"amount\":\"10000\"")

        assertFailsWith<IllegalArgumentException> { g.cancel(PaymentCancelRequest(providerPaymentId = TX)) }
        assertEquals(1, danal.requests.size)
    }

    @Test
    fun `every cancel failure is unknown - even a refusal prefix may answer our own lost cancel`(): Unit = FakeDanal().use { danal ->
        val g = gateway(danal.baseUrl)
        for ((status, body) in listOf(400 to answer("INVALID_AMOUNT"), 400 to answer("LIMIT_X"), 200 to answer("INVALID_AMOUNT"), 500 to answer("SYSTEM_ERROR"), 401 to answer("INVALID_KEY"), 200 to "{}")) {
            danal.on("/payments/cancel", status, body)
            assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { g.refund(refund(3000, 7000)) }, "$status $body")
        }
    }
}
