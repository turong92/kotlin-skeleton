package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentConfirmRequest
import dev.sumin.skeleton.payment.PaymentLookupQuery
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderPaymentStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowableOfType
import kotlin.test.Test

class PortOneLookupTest {
    private fun lookup(server: FakePortOne, body: String, status: Int = 200) = run {
        server.on("GET", "/payments/ord_1", status, body)
        gateway(server.baseUrl).lookup(PaymentLookupQuery(providerPaymentId = null, orderId = "ord_1"))
    }

    @Test
    fun `a paid payment is looked up by the order id with the PortOne secret header and the store id`(): Unit = FakePortOne().use { server ->
        val snapshot = lookup(server, payment("PAID"))!!

        assertThat(snapshot.status).isEqualTo(ProviderPaymentStatus.PAID)
        assertThat(snapshot.providerPaymentId).isEqualTo("ord_1")
        assertThat(snapshot.orderId).isEqualTo("ord_1")
        assertThat(snapshot.total).isEqualTo(PaymentAmount(10000, "KRW"))
        assertThat(snapshot.remaining).isEqualTo(PaymentAmount(10000, "KRW"))
        val req = server.requests.single()
        assertThat(req.auth).isEqualTo("PortOne test-api-secret")
        assertThat(req.query).isEqualTo("storeId=store-test")
    }

    @Test
    fun `cancellations become refunds and the remaining amount is total minus cancelled`(): Unit = FakePortOne().use { server ->
        val snapshot = lookup(server, payment("PARTIAL_CANCELLED", cancelled = 3000, cancellations = "[${cancellation("SUCCEEDED")},${cancellation("REQUESTED", id = "cx_2", amount = 1000)}]"))!!

        assertThat(snapshot.status).isEqualTo(ProviderPaymentStatus.PARTIALLY_REFUNDED)
        assertThat(snapshot.remaining).isEqualTo(PaymentAmount(7000, "KRW"))
        assertThat(snapshot.refunds.map { it.providerRefundId to it.amount.amount }).containsExactly("cx_1" to 3000L)
        assertThat(snapshot.pendingRefunds.map { it.providerRefundId }).containsExactly("cx_2")
    }

    @Test
    fun `cancelled failed ready and pending map to the ledger states`(): Unit = FakePortOne().use { server ->
        assertThat(lookup(server, payment("CANCELLED", cancelled = 10000))!!.status).isEqualTo(ProviderPaymentStatus.REFUNDED)
        assertThat(lookup(server, payment("FAILED"))!!.status).isEqualTo(ProviderPaymentStatus.FAILED)
        assertThat(lookup(server, payment("READY"))!!.status).isEqualTo(ProviderPaymentStatus.IN_PROGRESS)
        assertThat(lookup(server, payment("PAY_PENDING"))!!.status).isEqualTo(ProviderPaymentStatus.IN_PROGRESS)
    }

    @Test
    fun `an issued virtual account is not read as in progress so the window close never expires a payment still to be deposited`(): Unit = FakePortOne().use { server ->
        assertThatThrownBy { lookup(server, payment("VIRTUAL_ACCOUNT_ISSUED")) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { lookup(server, payment("SOMETHING_NEW")) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `not found is no payment and an answer for another payment is unreadable`(): Unit = FakePortOne().use { server ->
        assertThat(lookup(server, """{"type":"PAYMENT_NOT_FOUND","message":"x"}""", status = 404)).isNull()
        assertThatThrownBy { lookup(server, payment("PAID", id = "ord_other")) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `confirm reads the payment - paid is confirmed and an issued virtual account is pending`(): Unit = FakePortOne().use { server ->
        val provider = gateway(server.baseUrl)
        val request = PaymentConfirmRequest(providerPaymentId = "ord_1", amount = PaymentAmount(10000, "KRW"))

        server.on("GET", "/payments/ord_1", 200, payment("PAID"))
        val paid = provider.confirm(request)
        assertThat(paid.status).isEqualTo(PaymentOperationStatus.CONFIRMED)
        assertThat(paid.amount).isEqualTo(PaymentAmount(10000, "KRW"))

        server.on("GET", "/payments/ord_1", 200, payment("VIRTUAL_ACCOUNT_ISSUED"))
        assertThat(provider.confirm(request).status).isEqualTo(PaymentOperationStatus.PENDING)
        assertThat(server.requests.map { it.method }).containsOnly("GET")
    }

    @Test
    fun `a payment from a test channel is unreadable on a live gateway and a live one on a test gateway`(): Unit = FakePortOne().use { server ->
        val live = gateway(server.baseUrl)
        val test = gateway(server.baseUrl, properties(server.baseUrl).copy(testMode = true))
        val request = PaymentConfirmRequest(providerPaymentId = "ord_1", amount = PaymentAmount(10000, "KRW"))

        server.on("GET", "/payments/ord_1", 200, payment("PAID", channel = channel(type = "TEST")))
        assertThatThrownBy { live.confirm(request) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { live.lookup(PaymentLookupQuery(providerPaymentId = "ord_1", orderId = "ord_1")) }.isInstanceOf(PaymentProviderException::class.java)
        assertThat(test.confirm(request).status).isEqualTo(PaymentOperationStatus.CONFIRMED)

        server.on("GET", "/payments/ord_1", 200, payment("PAID"))
        assertThatThrownBy { test.lookup(PaymentLookupQuery(providerPaymentId = "ord_1", orderId = "ord_1")) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `a paid payment without its channel or from another store is unreadable and confirm refuses another channel key`(): Unit = FakePortOne().use { server ->
        assertThatThrownBy { lookup(server, payment("PAID", channel = null)) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { lookup(server, payment("PAID", storeId = "store-other")) }.isInstanceOf(PaymentProviderException::class.java)

        server.on("GET", "/payments/ord_1", 200, payment("PAID", channel = channel(key = "channel-key-other")))
        assertThatThrownBy { gateway(server.baseUrl).confirm(PaymentConfirmRequest(providerPaymentId = "ord_1", amount = PaymentAmount(10000, "KRW"))) }
            .isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `a 404 that is not PortOne's payment not found is unreadable not no payment`(): Unit = FakePortOne().use { server ->
        assertThatThrownBy { lookup(server, "<html>not found</html>", status = 404) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { lookup(server, portOneError("SOMETHING_ELSE"), status = 404) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `confirm declines definitively when PortOne says failed or not found and waits on ready`(): Unit = FakePortOne().use { server ->
        val provider = gateway(server.baseUrl)
        val request = PaymentConfirmRequest(providerPaymentId = "ord_1", amount = PaymentAmount(10000, "KRW"))

        server.on("GET", "/payments/ord_1", 200, payment("FAILED", channel = null, paidAt = null))
        assertThat(catchThrowableOfType(PaymentProviderException::class.java) { provider.confirm(request) }.providerError.definitive).isTrue()

        server.on("GET", "/payments/ord_1", 404, portOneError("PAYMENT_NOT_FOUND"))
        assertThat(catchThrowableOfType(PaymentProviderException::class.java) { provider.confirm(request) }.providerError.definitive).isTrue()

        server.on("GET", "/payments/ord_1", 200, payment("READY", channel = null, paidAt = null))
        assertThat(provider.confirm(request).status).isEqualTo(PaymentOperationStatus.PENDING)
    }

    @Test
    fun `an issued virtual account past its deposit deadline is expired`(): Unit = FakePortOne().use { server ->
        assertThat(lookup(server, payment("VIRTUAL_ACCOUNT_ISSUED", paidAt = null, method = virtualAccount("2026-12-28T09:00:00Z")))!!.status)
            .isEqualTo(ProviderPaymentStatus.EXPIRED)
        assertThatThrownBy { lookup(server, payment("VIRTUAL_ACCOUNT_ISSUED", paidAt = null, method = virtualAccount("2026-12-29T09:00:00Z"))) }
            .isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `a cancelled payment that was never paid is failed not refunded`(): Unit = FakePortOne().use { server ->
        assertThat(lookup(server, payment("CANCELLED", cancelled = 10000, paidAt = null))!!.status).isEqualTo(ProviderPaymentStatus.FAILED)
    }

    @Test
    fun `a payment key is accepted by shape only`() {
        val provider = gateway()
        assertThat(provider.acceptsPaymentKey("ord_1-abc")).isTrue()
        assertThat(provider.acceptsPaymentKey("../ord")).isFalse()
        assertThat(provider.answersByOrderId).isTrue()
    }
}
