package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.payment.CheckoutOrder
import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentWebhookRejectedException
import dev.sumin.skeleton.payment.WebhookDelivery
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import kotlin.test.Test

class PortOneWebhookTest {
    private val provider = gateway()

    private fun delivery(body: String, ts: Long = NOW.epochSecond, signature: String = sign("msg_1", ts, body)) = WebhookDelivery(
        headers = mapOf("Webhook-Id" to "msg_1", "Webhook-Timestamp" to ts.toString(), "Webhook-Signature" to signature),
        body = body.toByteArray(),
    )

    @Test
    fun `a correctly signed transaction event names the payment and the order`() {
        val envelope = provider.parse(delivery(webhookBody()))

        assertThat(provider.signed).isTrue()
        assertThat(envelope.eventKey).isEqualTo("msg_1")
        assertThat(envelope.eventType).isEqualTo("Transaction.Paid")
        assertThat(envelope.resourceType).isEqualTo("payment")
        assertThat(envelope.resourceId).isEqualTo("ord_1")
        assertThat(envelope.orderId).isEqualTo("ord_1")
    }

    @Test
    fun `any one of several signatures may match`() {
        val body = webhookBody()
        val wrong = sign("msg_1", NOW.epochSecond, body, key = "other".toByteArray())
        assertThat(provider.parse(delivery(body, signature = "$wrong ${sign("msg_1", NOW.epochSecond, body)}")).resourceId).isEqualTo("ord_1")
    }

    @Test
    fun `a wrong signature a changed body or missing headers are rejected`() {
        val body = webhookBody()
        assertThatThrownBy { provider.parse(delivery(body, signature = sign("msg_1", NOW.epochSecond, body, key = "other".toByteArray()))) }
            .isInstanceOf(PaymentWebhookRejectedException::class.java)
        assertThatThrownBy { provider.parse(delivery(webhookBody(paymentId = "ord_2"), signature = sign("msg_1", NOW.epochSecond, body))) }
            .isInstanceOf(PaymentWebhookRejectedException::class.java)
        assertThatThrownBy { provider.parse(WebhookDelivery(emptyMap(), body.toByteArray())) }
            .isInstanceOf(PaymentWebhookRejectedException::class.java)
    }

    @Test
    fun `a signature older or newer than the tolerance is rejected`() {
        val body = webhookBody()
        val old = NOW.epochSecond - 301
        val future = NOW.epochSecond + 301
        assertThatThrownBy { provider.parse(delivery(body, ts = old)) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
        assertThatThrownBy { provider.parse(delivery(body, ts = future)) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
        assertThat(provider.parse(delivery(body, ts = NOW.epochSecond - 299)).resourceId).isEqualTo("ord_1")
    }

    @Test
    fun `billing key and other events are not payment events`() {
        val envelope = provider.parse(delivery(webhookBody(type = "BillingKey.Issued")))
        assertThat(envelope.resourceType).isNotEqualTo("payment")
    }

    @Test
    fun `a virtual account issued event is not a payment event - the deposit event settles it`() {
        val envelope = provider.parse(delivery(webhookBody(type = "Transaction.VirtualAccountIssued")))
        assertThat(envelope.resourceType).isEqualTo("unsupported")
    }

    @Test
    fun `a timestamp beyond the calendar and an empty secret are rejected not crashed`() {
        val body = webhookBody()
        assertThatThrownBy { provider.parse(delivery(body, ts = Long.MAX_VALUE)) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
        val empty = gateway(props = properties().copy(webhookSecret = "whsec_"))
        assertThatThrownBy { empty.parse(delivery(body)) }.isInstanceOf(PaymentWebhookRejectedException::class.java)
    }

    @Test
    fun `checkout hands over the order id as payment id with the store id and channel key`() {
        val instruction = provider.checkout(CheckoutOrder(orderId = "ord_1", orderName = "주문", amount = PaymentAmount(10000, "KRW")))

        assertThat(instruction.provider).isEqualTo("portone")
        assertThat(instruction.orderId).isEqualTo("ord_1")
        assertThat(instruction.providerPaymentId).isEqualTo("ord_1")
        assertThat(instruction.attributes).containsEntry("storeId", "store-test").containsEntry("channelKey", "channel-key-test")
        assertThat(provider.canOpenCheckout()).isTrue()
    }
}
