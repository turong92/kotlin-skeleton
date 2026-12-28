package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.payment.ConfirmDeclineCategory
import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentConfirmRequest
import dev.sumin.skeleton.payment.PaymentFailureOutcome
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentUnavailableException
import java.time.Duration
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.assertj.core.api.Assertions.assertThat

class DanalConfirmTest {
    private val request = PaymentConfirmRequest(providerPaymentId = TX, amount = PaymentAmount(10000, "KRW"), merchantReferenceId = "ord_1")

    @Test
    fun `a clean SUCCESS confirms with the ledger amount it sent`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/confirm", 200, answer())

        val result = gateway(danal.baseUrl).confirm(request)

        assertEquals(PaymentOperationStatus.CONFIRMED, result.status)
        assertEquals(TX, result.providerPaymentId)
        assertEquals(PaymentAmount(10000, "KRW"), result.amount)
        assertEquals("ord_1", result.trace.metadata["orderId"])
        val sent = danal.requests.single()
        assertEquals("Basic " + Base64.getEncoder().encodeToString("$SECRET:".toByteArray()), sent.auth)
        assertThat(sent.body).contains("\"method\":\"CARD\"").contains("\"transactionId\":\"$TX\"").contains("\"merchantId\":\"A010084435\"")
            .contains("\"amount\":10000").contains("\"orderId\":\"ord_1\"")
    }

    @Test
    fun `a SUCCESS naming another transaction is unknown`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/confirm", 200, answer(transactionId = "999"))
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).confirm(request) })
    }

    @Test
    fun `a SUCCESS naming another order is unknown`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/confirm", 200, answer(orderId = "ord_2"))
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).confirm(request) })
    }

    @Test
    fun `only won is supported by default`(): Unit =
        assertEquals(setOf("KRW"), DanalProperties().supportedCurrencies)

    @Test
    fun `a confirm in another currency is declined before anything is sent`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/confirm", 200, answer())
        val usd = request.copy(amount = PaymentAmount(1000, "USD"))

        assertEquals(PaymentFailureOutcome.DEFINITIVE, outcomeOf { gateway(danal.baseUrl).confirm(usd) })
        assertTrue(danal.requests.isEmpty())
    }

    @Test
    fun `a checkout in another currency is refused`(): Unit {
        assertFailsWith<PaymentUnavailableException> {
            gateway().checkout(dev.sumin.skeleton.payment.CheckoutOrder("ord_1", "cheer", PaymentAmount(1000, "USD")))
        }
    }

    @Test
    fun `a 4xx with a documented refusal prefix is a definitive decline`(): Unit = FakeDanal().use { danal ->
        for (code in listOf("LIMIT_EXCEEDED", "INVALID_CARD", "INACTIVE_MERCHANT", "UNREGISTERED_CARD")) {
            danal.on("/payments/confirm", 400, answer(code))
            assertEquals(PaymentFailureOutcome.DEFINITIVE, outcomeOf { gateway(danal.baseUrl).confirm(request) }, code)
        }
    }

    @Test
    fun `a 200 with a refusal prefix is a definitive decline too`(): Unit = FakeDanal().use { danal ->
        danal.on("/payments/confirm", 200, answer("LIMIT_DAILY"))
        assertEquals(PaymentFailureOutcome.DEFINITIVE, outcomeOf { gateway(danal.baseUrl).confirm(request) })
    }

    @Test
    fun `every other prefix, 5xx, 401, a timeout and a broken body are unknown`(): Unit = FakeDanal().use { danal ->
        for (code in listOf("INPROGRESSING_TX", "SYSTEM_ERROR", "CONTACT_SUPPORT", "ETC_ERROR", "SOMETHING_NEW")) {
            danal.on("/payments/confirm", 400, answer(code))
            assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).confirm(request) }, code)
        }
        danal.on("/payments/confirm", 500, answer("INVALID_X"))
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).confirm(request) }, "5xx")
        danal.on("/payments/confirm", 401, answer("INVALID_KEY"))
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).confirm(request) }, "401")
        danal.on("/payments/confirm", 200, "<html>")
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl).confirm(request) }, "broken")
        danal.on("/payments/confirm", 200, answer())
        danal.delayMillis = 1500
        assertEquals(PaymentFailureOutcome.UNKNOWN, outcomeOf { gateway(danal.baseUrl, Duration.ofMillis(300)).confirm(request) }, "timeout")
    }

    @Test
    fun `a malformed transaction id is refused before any call and decline codes map to categories`() {
        val danal = gateway()
        assertTrue(danal.acceptsPaymentKey(TX))
        assertFalse(danal.acceptsPaymentKey("../x"))
        assertFalse(danal.acceptsPaymentKey("1".repeat(33)))
        assertEquals(ConfirmDeclineCategory.LIMIT_OR_BALANCE, danal.confirmDeclineCategory("LIMIT_EXCEEDED"))
        assertEquals(ConfirmDeclineCategory.OTHER, danal.confirmDeclineCategory("INVALID_CARD"))
    }

    @Test
    fun `checkout hands only the public client key`() {
        val danal = gateway()
        assertTrue(danal.canOpenCheckout())
        val instruction = danal.checkout(dev.sumin.skeleton.payment.CheckoutOrder("ord_1", "cheer", PaymentAmount(10000, "KRW")))
        assertEquals("CL_TEST_clientvalue000", instruction.clientKey)
        assertNull(instruction.providerPaymentId)
        assertThat(instruction.toString()).doesNotContain(SECRET)
    }
}
