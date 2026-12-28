package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentConfirmRequest
import dev.sumin.skeleton.payment.PaymentLookupQuery
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.ProviderPaymentStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import kotlin.test.Test

/** 시험 채널(`sandbox`) 가르기와 한 주문 번호의 여러 시도. */
class PortOneV1AttemptsTest {
    private val byImp = PaymentLookupQuery(providerPaymentId = "imp_100", orderId = null)
    private val byOrder = PaymentLookupQuery(providerPaymentId = null, orderId = "ord_1")
    private val confirm = PaymentConfirmRequest(providerPaymentId = "imp_100", amount = PaymentAmount(10000, "KRW"), merchantReferenceId = "ord_1")

    @Test
    fun `a live store refuses a test channel payment from every lookup`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("paid", sandbox = true)))
        server.on("GET", "/payments/findAll/ord_1", 200, attempts(payment("paid", sandbox = true)))
        val provider = gateway(server.baseUrl)

        assertThatThrownBy { provider.lookup(byImp) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { provider.lookup(byOrder) }.isInstanceOf(PaymentProviderException::class.java)
        assertThatThrownBy { provider.confirm(confirm) }.isInstanceOfSatisfying(PaymentProviderException::class.java) { assertThat(it.providerError.definitive).isFalse() }
        assertThat(server.calls("/payments/imp_100").map { it.query }).containsOnlyNulls()
    }

    @Test
    fun `a test mode store asks for test channel payments and refuses a live one`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("paid", sandbox = true)), ok(payment("paid", sandbox = false)))
        val provider = gateway(server.baseUrl, testMode = true)

        assertThat(provider.lookup(byImp)!!.status).isEqualTo(ProviderPaymentStatus.PAID)
        assertThat(server.calls("/payments/imp_100").single().query).isEqualTo("include_sandbox=true")
        assertThatThrownBy { provider.lookup(byImp) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `an order lookup picks the paid attempt over a later abandoned window`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/findAll/ord_1", 200, attempts(payment("ready", impUid = "imp_b"), payment("paid", impUid = "imp_a")))

        val snapshot = gateway(server.baseUrl).lookup(byOrder)!!

        assertThat(snapshot.providerPaymentId).isEqualTo("imp_a")
        assertThat(snapshot.status).isEqualTo(ProviderPaymentStatus.PAID)
    }

    @Test
    fun `an order lookup with no paid attempt answers the latest one and none is no payment`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/findAll/ord_1", 200, attempts(payment("ready", impUid = "imp_b"), payment("failed", impUid = "imp_a")), attempts())
        val provider = gateway(server.baseUrl)

        assertThat(provider.lookup(byOrder)!!.providerPaymentId).isEqualTo("imp_b")
        assertThat(provider.lookup(byOrder)).isNull()
    }

    @Test
    fun `an order lookup that does not see every attempt is unreadable`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/findAll/ord_1", 200, attempts(payment("failed"), next = 2))
        assertThatThrownBy { gateway(server.baseUrl).lookup(byOrder) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `an unsettled virtual account whose order was paid by card answers the card payment so the ledger hands it to a person`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("ready", payMethod = "vbank", vbankNum = "1234567890")))
        server.on("GET", "/payments/findAll/ord_1", 200, attempts(payment("paid", impUid = "imp_card"), payment("ready", payMethod = "vbank", vbankNum = "1234567890")))

        val snapshot = gateway(server.baseUrl).lookup(byImp)!!

        assertThat(snapshot.providerPaymentId).isEqualTo("imp_card")
        assertThat(snapshot.status).isEqualTo(ProviderPaymentStatus.PAID)
    }

    @Test
    fun `a paid attempt answers itself without listing the order`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("paid")))
        assertThat(gateway(server.baseUrl).lookup(byImp)!!.providerPaymentId).isEqualTo("imp_100")
        assertThat(server.calls("/payments/findAll/ord_1")).isEmpty()
    }

    @Test
    fun `confirm of a failed attempt is not a refusal while another attempt of the order is paid`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("failed")))
        server.on("GET", "/payments/findAll/ord_1", 200, attempts(payment("failed"), payment("paid", impUid = "imp_a")))

        assertThatThrownBy { gateway(server.baseUrl).confirm(confirm) }.isInstanceOfSatisfying(PaymentProviderException::class.java) {
            assertThat(it.providerError.definitive).isFalse()
        }
    }

    @Test
    fun `an amount that is not a whole number is unreadable - the module reads KRW minor units only`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("paid", amountJson = "10000.5")))
        assertThatThrownBy { gateway(server.baseUrl).lookup(byImp) }.isInstanceOf(PaymentProviderException::class.java)
    }

    @Test
    fun `a cancelled payment with a cancel history is refunded even when its paid time is gone`(): Unit = FakeIamport().use { server ->
        server.on("GET", "/payments/imp_100", 200, ok(payment("cancelled", cancelAmount = 10000, paidAt = 0, cancelHistory = "[${cancelEntry(amount = 10000)}]")))
        assertThat(gateway(server.baseUrl).lookup(byImp)!!.status).isEqualTo(ProviderPaymentStatus.REFUNDED)
    }
}
