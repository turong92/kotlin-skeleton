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
import dev.sumin.skeleton.payment.PaymentProviderError
import dev.sumin.skeleton.payment.PaymentProviderException
import dev.sumin.skeleton.payment.PaymentRefundRequest
import dev.sumin.skeleton.payment.PaymentSnapshot
import dev.sumin.skeleton.payment.PaymentWebhookGateway
import dev.sumin.skeleton.payment.PaymentWebhookRejectedException
import dev.sumin.skeleton.payment.ProviderPaymentStatus
import dev.sumin.skeleton.payment.ProviderRefund
import dev.sumin.skeleton.payment.ProviderTrace
import dev.sumin.skeleton.payment.WebhookDelivery
import dev.sumin.skeleton.payment.WebhookEnvelope
import java.time.Instant
import org.springframework.http.HttpHeaders
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule

/**
 * 포트원 V2 결제사. **창 마감형**이다: 결제창(브라우저 SDK)이 끝나면 결제가 이미 끝나 있고 서버 승인 호출이 없다 - 서버는 조회(`GET /payments/{paymentId}`)로 확정한다.
 * 결제 id(`paymentId`)는 우리가 정한다 = 주문 id. 그래서 주문 번호로 조회된다([answersByOrderId]).
 * 가상계좌 발급(`VIRTUAL_ACCOUNT_ISSUED`)은 진행 중으로 읽지 않는다 - 창 마감 결제사의 「진행 중」은 장부가 만료로 닫으므로, 입금을 기다리는 결제는 모름(예외)으로 남겨 「확인 필요」로 보내고 입금 웹훅이 맞춘다.
 */
class PortOnePaymentProvider(
    private val httpClient: ExternalHttpClient,
    private val properties: PortOneProperties,
    private val time: TimeProvider,
) : PaymentProvider, PaymentLookupGateway, PaymentCheckoutGateway, PaymentWebhookGateway {
    override val providerId: String = properties.providerId
    override val supportedCurrencies: Set<String> = properties.supportedCurrencies
    override val supportedCountries: Set<String> = properties.supportedCountries
    override val mode: PaymentMode get() = if (properties.testMode) PaymentMode.TEST else PaymentMode.LIVE
    override val signed: Boolean = true
    override val answersByOrderId: Boolean = true

    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val lookupMapper = PortOneErrorMapper(providerId, definitiveAllowed = false)
    private val cancelMapper = PortOneErrorMapper(providerId)

    override fun acceptsPaymentKey(providerPaymentId: String): Boolean = SAFE_ID.matches(providerPaymentId)

    override fun confirm(request: PaymentConfirmRequest): PaymentOperationResult {
        val payment = fetch(request.providerPaymentId)
        val status = when (payment.text("status")) {
            "PAID" -> PaymentOperationStatus.CONFIRMED
            "VIRTUAL_ACCOUNT_ISSUED", "READY", "PAY_PENDING", "PENDING" -> PaymentOperationStatus.PENDING
            "FAILED" -> PaymentOperationStatus.FAILED
            else -> throw unreadable()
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
        val payment = try {
            fetch(id)
        } catch (e: PaymentProviderException) {
            if (e.providerError.upstreamStatus == 404) return null
            throw e
        }
        val status = when (payment.text("status")) {
            "PAID" -> ProviderPaymentStatus.PAID
            "PARTIAL_CANCELLED" -> ProviderPaymentStatus.PARTIALLY_REFUNDED
            "CANCELLED" -> ProviderPaymentStatus.REFUNDED
            "FAILED" -> ProviderPaymentStatus.FAILED
            "READY", "PAY_PENDING", "PENDING" -> ProviderPaymentStatus.IN_PROGRESS
            // VIRTUAL_ACCOUNT_ISSUED 와 모르는 상태는 모름 - IN_PROGRESS 면 창 마감 장부가 만료로 닫는다
            else -> throw unreadable(AWAITING_OR_UNKNOWN)
        }
        val total = amountOf(payment, "total")
        val cancelled = payment?.get("amount")?.get("cancelled")?.takeIf { it.isNumber }?.asLong() ?: throw unreadable()
        val cancellations = payment.get("cancellations")?.takeIf { it.isArray }?.toList().orEmpty()
        fun refundsIn(state: String) = cancellations.filter { it.text("status") == state }.map {
            ProviderRefund(
                providerRefundId = it.text("id") ?: throw unreadable(),
                amount = PaymentAmount(it.get("totalAmount")?.asLong() ?: throw unreadable(), total.currency),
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
        cancelCall(request.providerPaymentId, request.amount.amount, request.reason, request.expectedRemaining?.let { it + request.amount.amount })

    override fun cancel(request: PaymentCancelRequest): PaymentOperationResult =
        cancelCall(request.providerPaymentId, request.amount?.amount, request.reason, null)

    private fun cancelCall(id: String, amount: Long?, reason: String?, currentCancellable: Long?): PaymentOperationResult {
        if (!SAFE_ID.matches(id)) throw unreadable()
        val body = linkedMapOf<String, Any?>("storeId" to properties.storeId.ifBlank { null }, "reason" to (reason?.ifBlank { null } ?: DEFAULT_REASON))
        amount?.let { body["amount"] = it }
        currentCancellable?.let { body["currentCancellableAmount"] = it }
        val response = requireNotNull(
            httpClient.post(clientName = properties.clientName, path = "/payments/{id}/cancel", body = body.filterValues { it != null }, responseType = String::class.java) {
                baseUrl(properties.resolvedBaseUrl)
                uriVariable("id", id)
                header(HttpHeaders.AUTHORIZATION, "PortOne ${properties.apiSecret}")
                timeout(properties.refundTimeout)
                loggingTag("payment.portone.cancel")
                errorMapper(cancelMapper)
            }.block(),
        )
        val cancellation = read(response)?.get("cancellation") ?: throw unreadable()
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
        val event = read(delivery.body.decodeToString()) ?: throw PaymentWebhookRejectedException()
        val type = event.text("type") ?: throw PaymentWebhookRejectedException()
        val paymentId = event.get("data").text("paymentId")?.takeIf { SAFE_ID.matches(it) }
        return if (type.startsWith(TRANSACTION_PREFIX) && paymentId != null) {
            WebhookEnvelope(eventKey = id!!, eventType = type, resourceType = PAYMENT_RESOURCE, resourceId = paymentId, orderId = paymentId)
        } else {
            WebhookEnvelope(eventKey = id!!, eventType = type, resourceType = UNSUPPORTED_RESOURCE, resourceId = paymentId ?: id)
        }
    }

    private fun fetch(id: String): JsonNode {
        if (!SAFE_ID.matches(id)) throw unreadable()
        val response = requireNotNull(
            httpClient.get(clientName = properties.clientName, path = "/payments/{id}", responseType = String::class.java) {
                baseUrl(properties.resolvedBaseUrl)
                uriVariable("id", id)
                if (properties.storeId.isNotBlank()) queryParam("storeId", properties.storeId)
                header(HttpHeaders.AUTHORIZATION, "PortOne ${properties.apiSecret}")
                timeout(properties.lookupTimeout)
                loggingTag("payment.portone.lookup")
                errorMapper(lookupMapper)
            }.block(),
        )
        val payment = read(response) ?: throw unreadable()
        if (payment.text("id") != id) throw unreadable()
        return payment
    }

    private fun amountOf(payment: JsonNode?, field: String): PaymentAmount {
        val value = payment?.get("amount")?.get(field)?.takeIf { it.isNumber }?.asLong() ?: throw unreadable()
        val currency = payment.text("currency") ?: throw unreadable()
        return PaymentAmount(value, currency)
    }

    private fun unreadable(code: String = UNREADABLE_RESPONSE): PaymentProviderException =
        PaymentProviderException(
            providerError = PaymentProviderError(
                provider = providerId, code = code, message = null, trace = ProviderTrace(provider = providerId, rawCode = code), upstreamStatus = 200, retryable = true,
            ),
            clientName = properties.clientName,
            method = "HTTP",
            uri = java.net.URI.create(properties.resolvedBaseUrl),
        )

    private fun read(text: String): JsonNode? = try {
        mapper.readTree(text)?.takeIf { it.isObject }
    } catch (_: Exception) {
        null
    }

    private fun JsonNode?.text(name: String): String? = this?.get(name)?.takeIf { it.isString || it.isNumber }?.asString()?.takeIf { it.isNotBlank() }

    private fun JsonNode?.instant(name: String): Instant? = text(name)?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private companion object {
        const val CHECKOUT_KIND = "PORTONE_CHECKOUT"
        const val PAYMENT_RESOURCE = "payment"
        const val UNSUPPORTED_RESOURCE = "unsupported"
        const val TRANSACTION_PREFIX = "Transaction."
        const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
        const val AWAITING_OR_UNKNOWN = "PAYMENT_NOT_SETTLED"
        const val DEFAULT_REASON = "refund"
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,100}")
    }
}
