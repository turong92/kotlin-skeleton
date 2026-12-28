package dev.sumin.skeleton.payment.portone.v1

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentCancelRequest
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.PaymentRefundRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import tools.jackson.databind.json.JsonMapper
import kotlin.test.Test

class PortOneV1RefundTest {
    private val json = JsonMapper.builder().build()
    private fun refund(expectedRemaining: Long? = 7000) =
        PaymentRefundRequest(providerPaymentId = "imp_100", amount = PaymentAmount(3000, "KRW"), reason = "고객 요청", expectedRemaining = expectedRemaining)

    private fun FakeIamport.cancelBody() = json.readTree(calls("/payments/cancel").last().body)

    @Test
    fun `the cancel request names the payment and carries amount reason and the balance before this cancel as checksum`(): Unit = FakeIamport().use { server ->
        server.on("POST", "/payments/cancel", 200, ok(payment("paid", cancelAmount = 3000, cancelHistory = "[${cancelEntry()}]")))

        val result = gateway(server.baseUrl).refund(refund())

        assertThat(result.status).isEqualTo(PaymentOperationStatus.REFUNDED)
        assertThat(result.amount).isEqualTo(PaymentAmount(3000, "KRW"))
        assertThat(result.trace.providerOperationId).isEqualTo("cx_1")
        val req = server.calls("/payments/cancel").single()
        assertThat(req.auth).isEqualTo("tok_1")
        assertThat(req.contentType).startsWith("application/json")
        val body = server.cancelBody()
        assertThat(body.get("imp_uid").asString()).isEqualTo("imp_100")
        assertThat(body.has("merchant_uid")).isFalse()
        assertThat(body.get("amount").asLong()).isEqualTo(3000)
        assertThat(body.get("reason").asString()).isEqualTo("고객 요청")
        // 장부의 expectedRemaining 은 「이 환불 뒤」, 아임포트의 checksum 은 「이 요청 전」 취소 가능 잔액이다.
        assertThat(body.get("checksum").asLong()).isEqualTo(10000)
    }

    @Test
    fun `this cancel is the latest line of the history whatever order the lines come in`(): Unit = FakeIamport().use { server ->
        val history = "[${cancelEntry(id = "cx_2", amount = 2000, at = NOW.epochSecond - 5)},${cancelEntry(id = "cx_1", amount = 3000, at = NOW.epochSecond - 600)}]"
        server.on("POST", "/payments/cancel", 200, ok(payment("paid", cancelAmount = 5000, cancelHistory = history)))

        val result = gateway(server.baseUrl).refund(refund(expectedRemaining = 5000))

        assertThat(result.trace.providerOperationId).isEqualTo("cx_2")
        assertThat(result.amount).isEqualTo(PaymentAmount(2000, "KRW"))
    }

    @Test
    fun `a cancel answer from the other channel kind is unreadable`(): Unit = FakeIamport().use { server ->
        server.on("POST", "/payments/cancel", 200, ok(payment("paid", cancelAmount = 3000, cancelHistory = "[${cancelEntry()}]", sandbox = true)))
        val refused = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(refused.providerError.definitive).isFalse()
    }

    @Test
    fun `without the ledger's remaining the checksum is left out and a whole cancel sends no amount`(): Unit = FakeIamport().use { server ->
        server.on("POST", "/payments/cancel", 200, ok(payment("cancelled", cancelAmount = 10000)))
        val provider = gateway(server.baseUrl)

        provider.refund(refund(expectedRemaining = null))
        assertThat(server.cancelBody().has("checksum")).isFalse()

        assertThat(provider.cancel(PaymentCancelRequest(providerPaymentId = "imp_100")).status).isEqualTo(PaymentOperationStatus.REFUNDED)
        assertThat(server.cancelBody().has("amount")).isFalse()
        assertThat(server.cancelBody().has("checksum")).isFalse()
    }

    @Test
    fun `a non zero code on 200 is a refusal we cannot read so it is not definitive - it may be our own earlier cancel`(): Unit = FakeIamport().use { server ->
        server.on("POST", "/payments/cancel", 200, failure())
        val refused = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(refused.providerError.definitive).isFalse()
        assertThat(refused.providerError.message).isNull()
        assertThat(refused.toString()).doesNotContain("전액취소")
    }

    @Test
    fun `only a refused token is definitive - an upstream error is retryable and unknown`(): Unit = FakeIamport().use { server ->
        server.on("POST", "/payments/cancel", 401, """{"code":-1,"message":"Unauthorized","response":null}""")
        val unauthorized = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(unauthorized.providerError.definitive).isTrue()

        server.on("POST", "/payments/cancel", 502, """{"code":-1,"message":"x","response":null}""")
        val upstream = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(upstream.providerError.definitive).isFalse()
        assertThat(upstream.providerError.retryable).isTrue()
    }
}
