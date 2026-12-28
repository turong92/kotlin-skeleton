package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.payment.CheckoutOrder
import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentLookupQuery
import dev.sumin.skeleton.payment.PaymentWebhookRejectedException
import dev.sumin.skeleton.payment.ProviderPaymentStatus
import dev.sumin.skeleton.payment.WebhookDelivery
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import kotlin.test.Test

class PortOneV1WebhookTest {
    private val provider = gateway()

    private fun delivery(body: String) = WebhookDelivery(headers = mapOf("Content-Type" to "application/json"), body = body.toByteArray())

    @Test
    fun `an unsigned notice names the payment and the order only`() {
        val envelope = provider.parse(delivery(webhookBody()))

        assertThat(provider.signed).isFalse()
        assertThat(envelope.resourceType).isEqualTo("payment")
        assertThat(envelope.resourceId).isEqualTo("imp_100")
        assertThat(envelope.orderId).isEqualTo("ord_1")
        assertThat(envelope.eventType).isEqualTo("paid")
        assertThat(envelope.storedPayload).isNull()
    }

    @Test
    fun `the virtual account issued notice is not a payment event so the ledger does not look up an unsettled deposit`(): Unit {
        assertThat(provider.parse(delivery(webhookBody(status = "ready"))).resourceType).isNotEqualTo("payment")
    }

    @Test
    fun `the same notice is one event and a new status is another`() {
        val first = provider.parse(delivery(webhookBody()))
        assertThat(provider.parse(delivery(webhookBody())).eventKey).isEqualTo(first.eventKey)
        assertThat(provider.parse(delivery(webhookBody(status = "cancelled"))).eventKey).isNotEqualTo(first.eventKey)
    }

    @Test
    fun `the notice is never believed - the ledger confirms by looking the payment up and the lookup decides`(): Unit = FakeIamport().use { server ->
        // 본문은 paid 라고 하지만 조회가 failed 라고 하면 failed 다.
        val envelope = gateway(server.baseUrl).parse(delivery(webhookBody(status = "paid")))
        server.on("GET", "/payments/${envelope.resourceId}", 200, ok(payment("failed")))

        val snapshot = gateway(server.baseUrl).lookup(PaymentLookupQuery(providerPaymentId = envelope.resourceId, orderId = envelope.orderId))

        assertThat(snapshot!!.status).isEqualTo(ProviderPaymentStatus.FAILED)
    }

    @Test
    fun `a body without a usable imp uid is rejected`() {
        assertThatThrownBy { provider.parse(delivery("""{"merchant_uid":"ord_1","status":"paid"}""")) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
        assertThatThrownBy { provider.parse(delivery(webhookBody(impUid = "../x"))) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
        assertThatThrownBy { provider.parse(delivery("imp_uid=imp_100&merchant_uid=ord_1")) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
    }

    @Test
    fun `checkout hands over the order id as merchant uid with the merchant code and channel key`() {
        val instruction = provider.checkout(CheckoutOrder(orderId = "ord_1", orderName = "주문", amount = PaymentAmount(10000, "KRW")))

        assertThat(instruction.provider).isEqualTo("portone-v1")
        assertThat(instruction.orderId).isEqualTo("ord_1")
        assertThat(instruction.providerPaymentId).isNull()
        assertThat(instruction.attributes).containsEntry("impCode", "imp00000000").containsEntry("channelKey", "channel-key-test")
        assertThat(provider.canOpenCheckout()).isTrue()
        assertThat(provider.answersByOrderId).isTrue()
        assertThat(provider.acceptsPaymentKey("imp_100")).isTrue()
        assertThat(provider.acceptsPaymentKey("../imp")).isFalse()
    }
}
