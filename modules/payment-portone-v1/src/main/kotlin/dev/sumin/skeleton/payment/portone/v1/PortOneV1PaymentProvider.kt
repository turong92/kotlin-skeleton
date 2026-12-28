package dev.sumin.skeleton.payment.portone.v1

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
import java.security.MessageDigest
import java.time.Instant
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * 포트원 V1(아임포트 REST) 결제사. **창 마감형**이다: 결제창(`IMP.request_pay`)이 끝나면 결제가 이미 끝나 있고 서버 승인 호출이 없다 - 서버는 조회로 확정한다.
 * 주문 번호(`merchant_uid`)는 우리가 정한다 = 주문 id, 결제 번호(`imp_uid`)는 포트원이 정해 결제창이 돌려준다. 주문 번호로도 조회된다([answersByOrderId]).
 * 가상계좌 발급(`ready` + `vbank_num`)은 진행 중으로 읽지 않는다 - 창 마감 결제사의 「진행 중」은 장부가 만료로 닫으므로, 입금을 기다리는 결제는 모름(예외)으로 남겨 「확인 필요」로 보내고 입금 웹훅이 맞춘다.
 * 웹훅에는 서명이 없다([signed]=false) - 주소의 비밀 조각이 지키고, 본문은 어느 결제인지만 말한다(장부가 조회로 확정한다).
 */
class PortOneV1PaymentProvider(
    httpClient: ExternalHttpClient,
    private val properties: PortOneV1Properties,
    private val time: TimeProvider,
) : PaymentProvider, PaymentLookupGateway, PaymentCheckoutGateway, PaymentWebhookGateway {
    override val providerId: String = properties.providerId
    override val supportedCurrencies: Set<String> = properties.supportedCurrencies
    override val supportedCountries: Set<String> = properties.supportedCountries
    override val mode: PaymentMode get() = if (properties.testMode) PaymentMode.TEST else PaymentMode.LIVE
    override val signed: Boolean = false
    override val answersByOrderId: Boolean = true

    private val api = PortOneV1Api(httpClient, properties, time)
    private val reads = PortOneV1Attempts(api, properties.testMode)
    private val mapper = JsonMapper.builder().build()

    override fun acceptsPaymentKey(providerPaymentId: String): Boolean = SAFE_ID.matches(providerPaymentId)

    /**
     * 승인 호출이 없으니 imp_uid 로 조회해 답한다. 포트원이 「없다」(아임포트 모양의 404) · 「실패」(`failed`)라고 하면 **확정 거절**이다 -
     * 장부가 주문을 닫아도 같은 주문의 늦은 결제는 창 마감 장부가 웹훅 · 다시 열기로 되살린다. 그 밖(다른 주문 · 읽지 못함)은 모름.
     */
    override fun confirm(request: PaymentConfirmRequest): PaymentOperationResult {
        val payment = reads.byImpUid(request.providerPaymentId) ?: throw refusal(request.merchantReferenceId, NOT_FOUND, 404)
        // 결제창이 돌려준 imp_uid 가 다른 주문의 결제면 받지 않는다 - 주문 번호로 다시 물으면 이 주문의 결제가 나온다
        request.merchantReferenceId?.takeIf { it.isNotBlank() }?.let { if (payment.text("merchant_uid") != it) throw api.unreadable() }
        val status = when (payment.text("status")) {
            "paid" -> PaymentOperationStatus.CONFIRMED
            "ready" -> PaymentOperationStatus.PENDING
            "failed" -> throw refusal(payment.text("merchant_uid"), PAYMENT_FAILED, 400)
            else -> throw api.unreadable()
        }
        return PaymentOperationResult(
            provider = providerId,
            providerPaymentId = request.providerPaymentId,
            status = status,
            amount = amountOf(payment),
            trace = ProviderTrace(provider = providerId, providerOperationId = payment.text("pg_tid"), rawStatus = payment.text("status")),
            paidAt = payment.epoch("paid_at"),
        )
    }

    /**
     * imp_uid 로 물었는데 그 시도가 결제된 적이 없으면, 같은 주문 번호에 결제된 다른 시도가 있는지 한 번 더 본다 - 있으면 그 시도를 답한다
     * (결제 키가 다르니 장부가 「주문 불일치」로 사람에게 넘긴다. 가상계좌를 두고 카드로 낸 주문 · 결제창을 두 번 연 주문이 조용히 닫히지 않게).
     */
    override fun lookup(query: PaymentLookupQuery): PaymentSnapshot? {
        query.providerPaymentId?.let { id ->
            val payment = reads.byImpUid(id) ?: return null
            return snapshot(if (payment.wasPaid()) payment else reads.paidAttempt(payment.text("merchant_uid") ?: throw api.unreadable()) ?: payment)
        }
        return query.orderId?.let(reads::byMerchantUid)?.let(::snapshot)
    }

    private fun snapshot(payment: JsonNode): PaymentSnapshot {
        val total = amountOf(payment)
        val cancelled = payment.whole("cancel_amount") ?: throw api.unreadable()
        val status = when (payment.text("status")) {
            "paid" -> if (cancelled <= 0) ProviderPaymentStatus.PAID else if (cancelled < total.amount) ProviderPaymentStatus.PARTIALLY_REFUNDED else ProviderPaymentStatus.REFUNDED
            // 결제된 적 없는 취소(결제 시각 · 취소 금액 · 취소 내역이 모두 없음)는 돈이 오간 적이 없다 - 환불로 읽으면 장부가 결제로 맞춘다
            "cancelled" -> if (payment.wasPaid()) ProviderPaymentStatus.REFUNDED else ProviderPaymentStatus.FAILED
            "failed" -> ProviderPaymentStatus.FAILED
            // 입금을 기다리는 가상계좌와 모르는 상태는 모름 - IN_PROGRESS 면 창 마감 장부가 만료로 닫는다. 입금 기한(`vbank_date`)이 지났으면 만료
            "ready" -> when {
                payment.text("vbank_num") == null -> ProviderPaymentStatus.IN_PROGRESS
                payment.epoch("vbank_date")?.isBefore(time.now()) == true -> ProviderPaymentStatus.EXPIRED
                else -> throw api.unreadable(AWAITING_OR_UNKNOWN)
            }
            else -> throw api.unreadable(AWAITING_OR_UNKNOWN)
        }
        val refunds = payment.get("cancel_history")?.takeIf { it.isArray }?.toList().orEmpty().map {
            ProviderRefund(
                providerRefundId = it.text("cancellation_id") ?: it.text("pg_tid") ?: throw api.unreadable(),
                amount = PaymentAmount(it.whole("amount") ?: throw api.unreadable(), total.currency),
                at = it.epoch("cancelled_at") ?: throw api.unreadable(),
            )
        }
        return PaymentSnapshot(
            providerPaymentId = payment.text("imp_uid") ?: throw api.unreadable(),
            orderId = payment.text("merchant_uid") ?: throw api.unreadable(),
            status = status,
            total = total,
            remaining = PaymentAmount((total.amount - cancelled).coerceAtLeast(0), total.currency),
            method = null,
            paidAt = payment.epoch("paid_at"),
            refunds = refunds,
        )
    }

    /** 장부의 `expectedRemaining` 은 「이 환불 뒤 남을 금액」, 아임포트의 `checksum` 은 「이 요청 전 취소 가능 잔액」이라 환불액을 더해 싣는다 - 잔액이 다르면 포트원이 취소하지 않는다. */
    override fun refund(request: PaymentRefundRequest): PaymentOperationResult =
        cancelCall(request.providerPaymentId, request.amount.amount, request.reason, request.expectedRemaining?.let { it + request.amount.amount })

    override fun cancel(request: PaymentCancelRequest): PaymentOperationResult =
        cancelCall(request.providerPaymentId, request.amount?.amount, request.reason, null)

    private fun cancelCall(impUid: String, amount: Long?, reason: String?, checksum: Long?): PaymentOperationResult {
        if (!SAFE_ID.matches(impUid)) throw api.unreadable()
        val body = linkedMapOf<String, Any>("imp_uid" to impUid, "reason" to (reason?.ifBlank { null } ?: DEFAULT_REASON))
        amount?.let { body["amount"] = it }
        checksum?.let { body["checksum"] = it }
        val payment = reads.checked(api.cancel(body))
        if (payment.text("imp_uid") != impUid) throw api.unreadable()
        // 이번 취소 = 취소 시각이 가장 늦은 줄(명세는 순서를 말하지 않는다). 금액을 실어야 장부가 응답을 맞춰 보고 곧바로 끝낸다(없으면 조회 정산이 맞춘다)
        val last = payment.get("cancel_history")?.takeIf { it.isArray }?.maxByOrNull { it.epoch("cancelled_at") ?: Instant.MIN }
        val currency = payment.text("currency")
        return PaymentOperationResult(
            provider = providerId,
            providerPaymentId = impUid,
            status = PaymentOperationStatus.REFUNDED,
            amount = last?.let { it.whole("amount") ?: throw api.unreadable() }?.takeIf { currency != null }?.let { PaymentAmount(it, currency!!) },
            trace = ProviderTrace(provider = providerId, providerOperationId = last.text("cancellation_id") ?: last.text("pg_tid"), rawStatus = payment.text("status")),
        )
    }

    override fun canOpenCheckout(): Boolean = properties.impCode.isNotBlank()

    /** `merchant_uid` = 주문 id. `imp_uid` 는 결제창이 정하므로 비운다(승인 요청이 들고 온다). */
    override fun checkout(order: CheckoutOrder): CheckoutInstruction = CheckoutInstruction(
        provider = providerId,
        kind = CHECKOUT_KIND,
        testMode = properties.testMode,
        orderId = order.orderId,
        orderName = order.orderName,
        amount = order.amount,
        attributes = buildMap {
            put("impCode", properties.impCode)
            if (properties.channelKey.isNotBlank()) put("channelKey", properties.channelKey)
        },
    )

    /** 본문의 `status` 는 사건 이름으로만 쓴다(포트원: 웹훅을 받으면 단건 조회로 「웹훅의 내용을 검증해야」). 같은 알림의 재전송은 본문이 같아 한 사건이 된다. */
    override fun parse(delivery: WebhookDelivery): WebhookEnvelope {
        val event = try {
            mapper.readTree(delivery.body)?.takeIf { it.isObject }
        } catch (_: Exception) {
            null
        } ?: throw PaymentWebhookRejectedException()
        val impUid = event.text("imp_uid")?.takeIf { SAFE_ID.matches(it) } ?: throw PaymentWebhookRejectedException()
        val eventType = event.text("status")?.takeIf { SAFE_STATUS.matches(it) } ?: UNKNOWN_EVENT
        return WebhookEnvelope(
            eventKey = MessageDigest.getInstance("SHA-256").digest(delivery.body).joinToString("") { "%02x".format(it) },
            eventType = eventType,
            // `ready` 알림은 가상계좌 발급이다 - 입금 전 조회는 모름이라 재시도 끝에 죽은 작업만 남기므로 결제 사건으로 넘기지 않는다(입금 알림 `paid` 가 맞춘다)
            resourceType = if (eventType == VBANK_ISSUED) VBANK_RESOURCE else PAYMENT_RESOURCE,
            resourceId = impUid,
            orderId = event.text("merchant_uid")?.takeIf { SAFE_ID.matches(it) },
        )
    }

    /** 이 imp_uid 는 없거나 실패했지만 같은 주문 번호에 결제된 시도가 있으면 확정 거절이 아니다(모름) - 주문을 닫으면 그 돈이 표시 없이 남는다. */
    private fun refusal(merchantUid: String?, code: String, status: Int): PaymentProviderException =
        if (merchantUid?.takeIf { it.isNotBlank() }?.let(reads::paidAttempt) != null) api.unreadable() else api.declined(code, status)

    private fun amountOf(payment: JsonNode): PaymentAmount {
        val value = payment.whole("amount") ?: throw api.unreadable()
        return PaymentAmount(value, payment.text("currency") ?: throw api.unreadable())
    }

    private companion object {
        const val CHECKOUT_KIND = "PORTONE_V1_CHECKOUT"
        const val PAYMENT_RESOURCE = "payment"
        const val VBANK_RESOURCE = "virtual_account"
        const val VBANK_ISSUED = "ready"
        const val NOT_FOUND = "PAYMENT_NOT_FOUND"
        const val PAYMENT_FAILED = "PAYMENT_FAILED"
        const val UNKNOWN_EVENT = "notice"
        const val AWAITING_OR_UNKNOWN = "PAYMENT_NOT_SETTLED"
        const val DEFAULT_REASON = "refund"
        val SAFE_STATUS = Regex("[a-z_]{1,40}")
    }
}
