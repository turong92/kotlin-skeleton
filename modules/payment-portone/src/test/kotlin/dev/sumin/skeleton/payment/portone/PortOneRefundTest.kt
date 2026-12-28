package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.PaymentRefundRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import tools.jackson.databind.json.JsonMapper
import kotlin.test.Test

class PortOneRefundTest {
    private val json = JsonMapper.builder().build()
    private fun refund(expectedRemaining: Long? = 7000) =
        PaymentRefundRequest(providerPaymentId = "ord_1", amount = PaymentAmount(3000, "KRW"), reason = "고객 요청", expectedRemaining = expectedRemaining)

    @Test
    fun `the cancel request carries amount reason store and the balance before this cancel`(): Unit = FakePortOne().use { server ->
        server.on("POST", "/payments/ord_1/cancel", 200, """{"cancellation":${cancellation("SUCCEEDED")}}""")

        val result = gateway(server.baseUrl).refund(refund())

        assertThat(result.status).isEqualTo(PaymentOperationStatus.REFUNDED)
        assertThat(result.providerOperationId).isEqualTo("cx_1")
        // 금액을 실어야 장부가 응답을 맞춰 보고 곧바로 끝낸다
        assertThat(result.amount).isEqualTo(PaymentAmount(3000, "KRW"))
        val req = server.requests.single()
        assertThat(req.auth).isEqualTo("PortOne test-api-secret")
        val body = json.readTree(req.body)
        assertThat(body.get("amount").asLong()).isEqualTo(3000)
        assertThat(body.get("reason").asString()).isEqualTo("고객 요청")
        assertThat(body.get("storeId").asString()).isEqualTo("store-test")
        // 장부의 expectedRemaining 은 「이 환불 뒤」, 포트원의 칸은 「이 요청 전」 잔액이다.
        assertThat(body.get("currentCancellableAmount").asLong()).isEqualTo(10000)
    }

    @Test
    fun `without the ledger's remaining the balance check is left out`(): Unit = FakePortOne().use { server ->
        server.on("POST", "/payments/ord_1/cancel", 200, """{"cancellation":${cancellation("REQUESTED")}}""")

        val result = gateway(server.baseUrl).refund(refund(expectedRemaining = null))

        assertThat(result.status).isEqualTo(PaymentOperationStatus.PENDING)
        assertThat(json.readTree(server.requests.single().body).has("currentCancellableAmount")).isFalse()
    }

    @Test
    fun `a failed cancellation is failed`(): Unit = FakePortOne().use { server ->
        server.on("POST", "/payments/ord_1/cancel", 200, """{"cancellation":${cancellation("FAILED")}}""")
        assertThat(gateway(server.baseUrl).refund(refund()).status).isEqualTo(PaymentOperationStatus.FAILED)
    }

    @Test
    fun `only listed refusals are definitive - a broken balance may be our own earlier cancel`(): Unit = FakePortOne().use { server ->
        server.on("POST", "/payments/ord_1/cancel", 400, portOneError("INVALID_REQUEST"))
        val invalid = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(invalid.providerError.definitive).isTrue()
        assertThat(invalid.providerError.code).isEqualTo("INVALID_REQUEST")

        server.on("POST", "/payments/ord_1/cancel", 409, portOneError("CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN"))
        val broken = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(broken.providerError.definitive).isFalse()

        server.on("POST", "/payments/ord_1/cancel", 502, portOneError("PG_PROVIDER"))
        val upstream = catchThrowableOfType(PaymentProviderException::class.java) { gateway(server.baseUrl).refund(refund()) }
        assertThat(upstream.providerError.definitive).isFalse()
        assertThat(upstream.providerError.retryable).isTrue()
    }
}
