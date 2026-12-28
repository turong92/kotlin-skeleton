package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentConfirmRequest
import dev.sumin.skeleton.payment.PaymentLookupQuery
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderPaymentStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import kotlin.test.Test

class PortOneV1LookupTest {
    private fun byOrder(server: FakeIamport, body: String, status: Int = 200) = run {
        server.on("GET", "/payments/find/ord_1", status, body)
        gateway(server.baseUrl).lookup(PaymentLookupQuery(providerPaymentId = null, orderId = "ord_1"))
    }

    @Test
    fun `a paid payment is found by the order id with the issued token`(): Unit = FakeIamport().use { server ->
        val snapshot = byOrder(server, ok(payment("paid")))!!

        assertThat(snapshot.status).isEqualTo(ProviderPaymentStatus.PAID)
        assertThat(snapshot.providerPaymentId).isEqualTo("imp_100")
        assertThat(snapshot.orderId).isEqualTo("ord_1")
        assertThat(snapshot.total).isEqualTo(PaymentAmount(10000, "KRW"))
        assertThat(snapshot.remaining).isEqualTo(PaymentAmount(10000, "KRW"))
        assertThat(snapshot.paidAt).isEqualTo(NOW.minusSeconds(60))
        val tokenCall = server.calls("/users/getToken").single()
        assertThat(tokenCall.body).contains("\"imp_key\":\"test-imp-key\"").contains("\"imp_secret\":\"test-imp-secret\"")
        assertThat(server.calls("/payments/find/ord_1").single().auth).isEqualTo("tok_1")
    }

    @Test
    fun `a lookup by imp uid uses the payment path and must answer for that payment`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("paid")), ok(payment("paid", impUid = "imp_other")))
        val provider = gateway(server.baseUrl)
        assertThat(provider.lookup(PaymentLookupQuery(providerPaymentId = "imp_100", orderId = null))!!.orderId).isEqualTo("ord_1")
        assertThatThrownBy { provider.lookup(PaymentLookupQuery(providerPaymentId = "imp_100", orderId = null)) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `a partial cancel stays paid in PortOne and is a partial refund here with its history`(): Unit = FakeIamport().use { server ->
        val snapshot = byOrder(server, ok(payment("paid", cancelAmount = 3000, cancelHistory = "[${cancelEntry()}]")))!!

        assertThat(snapshot.status).isEqualTo(ProviderPaymentStatus.PARTIALLY_REFUNDED)
        assertThat(snapshot.remaining).isEqualTo(PaymentAmount(7000, "KRW"))
        assertThat(snapshot.refunds.map { it.providerRefundId to it.amount.amount }).containsExactly("cx_1" to 3000L)
        assertThat(snapshot.refunds.single().at).isEqualTo(NOW.minusSeconds(30))
    }

    @Test
    fun `cancelled failed and an open card window map to the ledger states`(): Unit = FakeIamport().use { server ->
        assertThat(byOrder(server, ok(payment("cancelled", cancelAmount = 10000)))!!.status).isEqualTo(ProviderPaymentStatus.REFUNDED)
        assertThat(byOrder(server, ok(payment("failed")))!!.status).isEqualTo(ProviderPaymentStatus.FAILED)
        assertThat(byOrder(server, ok(payment("ready")))!!.status).isEqualTo(ProviderPaymentStatus.IN_PROGRESS)
    }

    @Test
    fun `a ready virtual account waiting for its deposit is not in progress so the window close never expires it`(): Unit = FakeIamport().use { server ->
        assertThatThrownBy { byOrder(server, ok(payment("ready", payMethod = "vbank", vbankNum = "1234567890"))) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { byOrder(server, ok(payment("something_new"))) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `a virtual account past its deposit deadline is expired`(): Unit = FakeIamport().use { server ->
        val late = byOrder(server, ok(payment("ready", payMethod = "vbank", vbankNum = "1234567890", vbankDate = NOW.epochSecond - 1)))
        assertThat(late!!.status).isEqualTo(ProviderPaymentStatus.EXPIRED)
    }

    @Test
    fun `a cancelled payment that was never paid is failed not refunded`(): Unit = FakeIamport().use { server ->
        assertThat(byOrder(server, ok(payment("cancelled", cancelAmount = 10000, paidAt = 0)))!!.status).isEqualTo(ProviderPaymentStatus.FAILED)
    }

    @Test
    fun `a 404 that is not the iamport answer - a proxy or a wrong base url - is unreadable not no payment`(): Unit = FakeIamport().use { server ->
        assertThatThrownBy { byOrder(server, "<html>Not Found</html>", status = 404) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `confirm closes a failed payment and a missing payment as a definitive refusal`(): Unit = FakeIamport().use { server ->
        val provider = gateway(server.baseUrl)
        val request = PaymentConfirmRequest(providerPaymentId = "imp_100", amount = PaymentAmount(10000, "KRW"), merchantReferenceId = "ord_1")
        server.on("GET", "/payments/imp_100", 200, ok(payment("failed")))
        assertThatThrownBy { provider.confirm(request) }.isInstanceOfSatisfying(PaymentProviderException::class.java) {
            assertThat(it.providerError.definitive).isTrue()
            assertThat(it.providerError.upstreamStatus).isBetween(400, 499)
        }
        server.on("GET", "/payments/imp_100", 404, """{"code":1,"message":"존재하지 않는 결제정보입니다.","response":null}""")
        assertThatThrownBy { provider.confirm(request) }.isInstanceOfSatisfying(PaymentProviderException::class.java) { assertThat(it.providerError.definitive).isTrue() }
        server.on("GET", "/payments/imp_100", 404, "<html>Not Found</html>")
        assertThatThrownBy { provider.confirm(request) }.isInstanceOfSatisfying(PaymentProviderException::class.java) { assertThat(it.providerError.definitive).isFalse() }
    }

    @Test
    fun `not found is no payment and a non zero code or another order is unreadable`(): Unit = FakeIamport().use { server ->
        assertThat(byOrder(server, """{"code":1,"message":"존재하지 않는 결제정보입니다.","response":null}""", status = 404)).isNull()
        assertThatThrownBy { byOrder(server, failure()) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { byOrder(server, ok(payment("paid", merchantUid = "ord_other"))) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `confirm reads the payment by imp uid and refuses one made for another order`(): Unit = FakeIamport().use { server ->
        val provider = gateway(server.baseUrl)
        val request = PaymentConfirmRequest(providerPaymentId = "imp_100", amount = PaymentAmount(10000, "KRW"), merchantReferenceId = "ord_1")

        server.on("GET", "/payments/imp_100", 200, ok(payment("paid")))
        val paid = provider.confirm(request)
        assertThat(paid.status).isEqualTo(PaymentOperationStatus.CONFIRMED)
        assertThat(paid.amount).isEqualTo(PaymentAmount(10000, "KRW"))

        server.on("GET", "/payments/imp_100", 200, ok(payment("ready", payMethod = "vbank", vbankNum = "1234567890")))
        assertThat(provider.confirm(request).status).isEqualTo(PaymentOperationStatus.PENDING)

        server.on("GET", "/payments/imp_100", 200, ok(payment("paid", merchantUid = "ord_other")))
        assertThatThrownBy { provider.confirm(request) }.isInstanceOf(PaymentProviderException::class.java)
        assertThat(server.requests.filter { it.method == "POST" }.map { it.path }).containsOnly("/users/getToken")
    }

    @Test
    fun `the token is reused until a minute before it expires and dropped after a 401`(): Unit = FakeIamport().use { server ->
        val clock = Clock()
        server.on("POST", "/users/getToken", 200, token("tok_1"), token("tok_2", now = NOW.plusSeconds(1750)), token("tok_3", now = NOW.plusSeconds(1750)))
        server.on("GET", "/payments/find/ord_1", 200, ok(payment("paid")))
        val provider = gateway(server.baseUrl, clock)
        val query = PaymentLookupQuery(providerPaymentId = null, orderId = "ord_1")

        provider.lookup(query)
        clock.now = NOW.plusSeconds(1700)
        provider.lookup(query)
        assertThat(server.calls("/users/getToken")).hasSize(1)

        clock.now = NOW.plusSeconds(1750)
        provider.lookup(query)
        assertThat(server.calls("/users/getToken")).hasSize(2)
        assertThat(server.calls("/payments/find/ord_1").last().auth).isEqualTo("tok_2")

        server.on("GET", "/payments/find/ord_1", 401, """{"code":-1,"message":"Unauthorized","response":null}""")
        assertThatThrownBy { provider.lookup(query) }.isInstanceOf(PaymentProviderException::class.java)
        server.on("GET", "/payments/find/ord_1", 200, ok(payment("paid")))
        provider.lookup(query)
        assertThat(server.calls("/users/getToken")).hasSize(3)
        assertThat(server.calls("/payments/find/ord_1").last().auth).isEqualTo("tok_3")
    }

    @Test
    fun `a refused token request is unreadable and nothing else is called`(): Unit = FakeIamport().use { server ->
        server.on("POST", "/users/getToken", 401, """{"code":-1,"message":"imp_key, imp_secret 를 확인하세요","response":null}""")
        assertThatThrownBy { byOrder(server, ok(payment("paid"))) }.isInstanceOf(PaymentProviderException::class.java)
        assertThat(server.calls("/payments/find/ord_1")).isEmpty()
    }
}
