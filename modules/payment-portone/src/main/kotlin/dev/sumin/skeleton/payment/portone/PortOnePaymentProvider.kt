package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.payment.CheckoutInstruction
import dev.sumin.skeleton.payment.CheckoutOrder
import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentCancelRequest
import dev.sumin.skeleton.payment.PaymentCheckoutGateway
import dev.sumin.skeleton.payment.PaymentConfirmRequest
import dev.sumin.skeleton.payment.PaymentLookupGateway
import dev.sumin.skeleton.payment.PaymentLookupQuery
import dev.sumin.skeleton.payment.PaymentMode
import dev.sumin.skeleton.payment.PaymentOperationResult
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentProvider
import dev.sumin.skeleton.payment.PaymentRefundRequest
import dev.sumin.skeleton.payment.PaymentSnapshot
import dev.sumin.skeleton.payment.PaymentWebhookGateway
import dev.sumin.skeleton.payment.PaymentWebhookRejectedException
import dev.sumin.skeleton.payment.ProviderPaymentStatus
import dev.sumin.skeleton.payment.ProviderRefund
import dev.sumin.skeleton.payment.ProviderTrace
import dev.sumin.skeleton.payment.WebhookDelivery
import dev.sumin.skeleton.payment.WebhookEnvelope
import dev.sumin.skeleton.payment.portone.PortOneApi.Companion.SAFE_ID
import tools.jackson.databind.JsonNode

/**
 * 포트원 V2 결제사. **창 마감형**이다: 결제창(브라우저 SDK)이 끝나면 결제가 이미 끝나 있고 서버 승인 호출이 없다 - 서버는 조회(`GET /payments/{paymentId}`)로 확정한다.
 * 결제 id(`paymentId`)는 우리가 정한다 = 주문 id. 그래서 주문 번호로 조회된다([answersByOrderId]).
 * 가상계좌 발급(`VIRTUAL_ACCOUNT_ISSUED`)은 진행 중으로 읽지 않는다 - 창 마감 결제사의 「진행 중」은 장부가 만료로 닫으므로, 입금을 기다리는 결제는 모름(예외)으로 남겨 「확인 필요」로 보내고 입금 웹훅이 맞춘다. 입금 기한(`method.expiredAt`)이 지났으면 만료.
 */
class PortOnePaymentProvider(
    httpClient: ExternalHttpClient,
    private val properties: PortOneProperties,
    private val time: TimeProvider,
) : PaymentProvider, PaymentLookupGateway, PaymentCheckoutGateway, PaymentWebhookGateway {
    override val providerId: String = properties.providerId
    override val supportedCurrencies: Set<String> = properties.supportedCurrencies
    override val supportedCountries: Set<String> = properties.supportedCountries
    override val mode: PaymentMode get() = if (properties.testMode) PaymentMode.TEST else PaymentMode.LIVE
    override val signed: Boolean = true
    override val answersByOrderId: Boolean = true

    private val api = PortOneApi(httpClient, properties)

    override fun acceptsPaymentKey(providerPaymentId: String): Boolean = SAFE_ID.matches(providerPaymentId)

    /**
     * 승인 호출이 없으니 조회해 답한다. 포트원이 「없다」(`PAYMENT_NOT_FOUND`) · 「실패」(`FAILED`)라고 하면 **확정 거절**이다 -
     * 장부가 주문을 닫아도 같은 주문의 늦은 결제는 창 마감 장부가 웹훅 · 다시 열기로 되살린다. 결제창에 넘긴 채널 키와 다른 채널의 결제는 모름.
     */
    override fun confirm(request: PaymentConfirmRequest): PaymentOperationResult {
        val payment = api.find(request.providerPaymentId) ?: throw api.declined(PortOneApi.NOT_FOUND, 404)
        val channelKey = payment.get("channel").text("key")
        if (properties.channelKey.isNotBlank() && channelKey != null && channelKey != properties.channelKey) throw api.unreadable()
        val status = when (payment.text("status")) {
            "PAID" -> PaymentOperationStatus.CONFIRMED
            "VIRTUAL_ACCOUNT_ISSUED", "READY", "PAY_PENDING", "PENDING" -> PaymentOperationStatus.PENDING
            "FAILED" -> throw api.declined(PAYMENT_FAILED, 400)
            else -> throw api.unreadable()
        }
        return PaymentOperationResult(
            provider = providerId,
            providerPaymentId = request.providerPaymentId,
            status = status,
            amount = amountOf(payment, "total"),
            trace = ProviderTrace(provider = providerId, providerOperationId = payment.text("transactionId"), rawStatus = payment.text("status")),
            paidAt = payment.instant("paidAt"),
        )
    }

    override fun lookup(query: PaymentLookupQuery): PaymentSnapshot? {
        val id = (query.providerPaymentId ?: query.orderId)?.takeIf { SAFE_ID.matches(it) } ?: return null
        val payment = api.find(id) ?: return null
        val status = when (payment.text("status")) {
            "PAID" -> ProviderPaymentStatus.PAID
            "PARTIAL_CANCELLED" -> ProviderPaymentStatus.PARTIALLY_REFUNDED
            // 결제된 적 없는 취소(`paidAt` 없음)는 돈이 오간 적이 없다 - 환불로 읽으면 장부가 결제로 맞춘다
            "CANCELLED" -> if (payment.instant("paidAt") == null) ProviderPaymentStatus.FAILED else ProviderPaymentStatus.REFUNDED
            "FAILED" -> ProviderPaymentStatus.FAILED
            "READY", "PAY_PENDING", "PENDING" -> ProviderPaymentStatus.IN_PROGRESS
            // 입금 대기 가상계좌는 모름 - IN_PROGRESS 면 창 마감 장부가 만료로 닫는다. 입금 기한이 지났으면 만료
            "VIRTUAL_ACCOUNT_ISSUED" ->
                if (payment.get("method").instant("expiredAt")?.isBefore(time.now()) == true) ProviderPaymentStatus.EXPIRED else throw api.unreadable(AWAITING_OR_UNKNOWN)
            else -> throw api.unreadable(AWAITING_OR_UNKNOWN)
        }
        val total = amountOf(payment, "total")
        val cancelled = payment.get("amount")?.get("cancelled")?.takeIf { it.isNumber }?.asLong() ?: throw api.unreadable()
        val cancellations = payment.get("cancellations")?.takeIf { it.isArray }?.toList().orEmpty()
        fun refundsIn(state: String) = cancellations.filter { it.text("status") == state }.map {
            ProviderRefund(
                providerRefundId = it.text("id") ?: throw api.unreadable(),
                amount = PaymentAmount(it.get("totalAmount")?.takeIf { a -> a.isNumber }?.asLong() ?: throw api.unreadable(), total.currency),
                at = it.instant("cancelledAt") ?: it.instant("requestedAt") ?: time.now(),
            )
        }
        return PaymentSnapshot(
            providerPaymentId = id,
            orderId = id,
            status = status,
            total = total,
            remaining = PaymentAmount((total.amount - cancelled).coerceAtLeast(0), total.currency),
            method = null,
            paidAt = payment.instant("paidAt"),
            refunds = refundsIn("SUCCEEDED"),
            pendingRefunds = refundsIn("REQUESTED"),
        )
    }

    /** 장부의 `expectedRemaining` 은 「이 환불 뒤 남을 금액」, 포트원의 `currentCancellableAmount` 는 「이 요청 전 취소 가능 잔액」이라 환불액을 더해 싣는다 - 잔액이 다르면 포트원이 취소하지 않는다. */
    override fun refund(request: PaymentRefundRequest): PaymentOperationResult =
        cancelCall(request.providerPaymentId, request.amount.amount, request.amount.currency, request.reason, request.expectedRemaining?.let { it + request.amount.amount })

    override fun cancel(request: PaymentCancelRequest): PaymentOperationResult =
        cancelCall(request.providerPaymentId, request.amount?.amount, request.amount?.currency, request.reason, null)

    private fun cancelCall(id: String, amount: Long?, currency: String?, reason: String?, currentCancellable: Long?): PaymentOperationResult {
        val body = linkedMapOf<String, Any>("reason" to (reason?.ifBlank { null } ?: DEFAULT_REASON))
        properties.storeId.ifBlank { null }?.let { body["storeId"] = it }
        amount?.let { body["amount"] = it }
        currentCancellable?.let { body["currentCancellableAmount"] = it }
        val cancellation = api.cancel(id, body)
        val state = cancellation.text("status")
        return PaymentOperationResult(
            provider = providerId,
            providerPaymentId = id,
            status = when (state) {
                "SUCCEEDED" -> PaymentOperationStatus.REFUNDED
                "REQUESTED" -> PaymentOperationStatus.PENDING
                "FAILED" -> PaymentOperationStatus.FAILED
                else -> PaymentOperationStatus.UNKNOWN
            },
            // 금액을 실어야 장부가 응답을 맞춰 보고 곧바로 끝낸다(없으면 조회 정산이 맞춘다). 응답에 통화가 없어 요청 통화를 쓴다
            amount = cancellation.get("totalAmount")?.takeIf { it.isNumber }?.asLong()?.let { value -> currency?.let { PaymentAmount(value, it) } },
            trace = ProviderTrace(provider = providerId, providerOperationId = cancellation.text("id"), rawStatus = state),
        )
    }

    override fun canOpenCheckout(): Boolean = properties.storeId.isNotBlank() && properties.channelKey.isNotBlank()

    override fun checkout(order: CheckoutOrder): CheckoutInstruction = CheckoutInstruction(
        provider = providerId,
        kind = CHECKOUT_KIND,
        testMode = properties.testMode,
        orderId = order.orderId,
        orderName = order.orderName,
        amount = order.amount,
        attributes = mapOf("storeId" to properties.storeId, "channelKey" to properties.channelKey),
        providerPaymentId = order.orderId,
    )

    /** 본문의 상태 · 금액은 읽지 않는다(포트원: 「웹훅 메시지의 내용을 신뢰할 수 없다」) - 어느 결제인지만 꺼내고 장부가 조회로 확인한다. */
    override fun parse(delivery: WebhookDelivery): WebhookEnvelope {
        val headers = delivery.headers
        val id = headers["webhook-id"]
        if (!PortOneSignature.verify(id, headers["webhook-timestamp"], headers["webhook-signature"], delivery.body, properties.webhookSecret, time.now(), properties.signatureTolerance)) {
            throw PaymentWebhookRejectedException()
        }
        val event = api.read(delivery.body.decodeToString()) ?: throw PaymentWebhookRejectedException()
        val type = event.text("type") ?: throw PaymentWebhookRejectedException()
        val paymentId = event.get("data").text("paymentId")?.takeIf { SAFE_ID.matches(it) }
        // 가상계좌 발급 알림은 결제 사건이 아니다 - 입금 전 조회는 모름이라 재시도 끝에 죽은 작업만 남긴다(입금 알림 `Transaction.Paid` 가 맞춘다)
        return if (type.startsWith(TRANSACTION_PREFIX) && type != VBANK_ISSUED && paymentId != null) {
            WebhookEnvelope(eventKey = id!!, eventType = type, resourceType = PAYMENT_RESOURCE, resourceId = paymentId, orderId = paymentId)
        } else {
            WebhookEnvelope(eventKey = id!!, eventType = type, resourceType = UNSUPPORTED_RESOURCE, resourceId = paymentId ?: id)
        }
    }

    private fun amountOf(payment: JsonNode, field: String): PaymentAmount {
        val value = payment.get("amount")?.get(field)?.takeIf { it.isNumber }?.asLong() ?: throw api.unreadable()
        return PaymentAmount(value, payment.text("currency") ?: throw api.unreadable())
    }

    private companion object {
        const val CHECKOUT_KIND = "PORTONE_CHECKOUT"
        const val PAYMENT_RESOURCE = "payment"
        const val UNSUPPORTED_RESOURCE = "unsupported"
        const val TRANSACTION_PREFIX = "Transaction."
        const val VBANK_ISSUED = "Transaction.VirtualAccountIssued"
        const val PAYMENT_FAILED = "PAYMENT_FAILED"
        const val AWAITING_OR_UNKNOWN = "PAYMENT_NOT_SETTLED"
        const val DEFAULT_REASON = "refund"
    }
}
