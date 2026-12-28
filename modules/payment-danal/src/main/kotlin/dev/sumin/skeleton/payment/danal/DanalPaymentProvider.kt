package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.http.ExternalHttpClient
import dev.sumin.skeleton.payment.CheckoutInstruction
import dev.sumin.skeleton.payment.CheckoutOrder
import dev.sumin.skeleton.payment.ConfirmDeclineCategory
import dev.sumin.skeleton.payment.PaymentCancelRequest
import dev.sumin.skeleton.payment.PaymentCheckoutGateway
import dev.sumin.skeleton.payment.PaymentConfirmRequest
import dev.sumin.skeleton.payment.PaymentMode
import dev.sumin.skeleton.payment.PaymentOperationResult
import dev.sumin.skeleton.payment.PaymentOperationStatus
import dev.sumin.skeleton.payment.PaymentProvider
import dev.sumin.skeleton.payment.PaymentRefundRequest
import dev.sumin.skeleton.payment.ProviderTrace
import java.net.URI
import java.time.Duration
import java.util.Base64
import org.springframework.http.HttpHeaders
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * 다날 ONE API 카드 결제사. **서버 승인형**이다: 결제창(`DanalPayments(clientKey)`)이 인증을 마치면 서버가 `POST /payments/confirm` 으로 승인한다.
 *
 * **조회가 없다** - 이 모듈은 조회 · 결과 통보 · 가상계좌를 구현하지 않는다. 그래서:
 * - 승인 금액은 장부 값(요청 금액)이다. 응답이 다른 거래를 가리키면 모름이다.
 * - 환불은 [refundsWithoutLookup] 길로 간다. 취소 응답에 금액이 없어 결과 `amount` 를 비워 두므로, 장부는 어느 환불도 스스로 닫지 않고 운영자에게 넘긴다.
 * - 취소는 늘 부분 취소(`P`) + 금액이다. 장부의 환불 요청에는 앞선 환불이 있었는지가 실려 오지 않아, 전체 취소(`C`)를 보내도 되는지 증명할 수 없다.
 */
class DanalPaymentProvider(
    private val httpClient: ExternalHttpClient,
    private val properties: DanalProperties,
) : PaymentProvider, PaymentCheckoutGateway {
    override val providerId: String = properties.providerId
    override val supportedCurrencies: Set<String> = properties.supportedCurrencies
    override val supportedCountries: Set<String> = properties.supportedCountries
    override val mode: PaymentMode get() = if (properties.testMode) PaymentMode.TEST else PaymentMode.LIVE
    override val refundsWithoutLookup: Boolean = true

    private val mapper = JsonMapper.builder().build()
    private val confirmMapper = DanalErrorMapper(providerId, definitiveAllowed = true, mapper = mapper)
    private val cancelMapper = DanalErrorMapper(providerId, definitiveAllowed = false, mapper = mapper)
    private val authorization = "Basic " + Base64.getEncoder().encodeToString("${properties.secretKey}:".toByteArray())

    override fun acceptsPaymentKey(providerPaymentId: String): Boolean = SAFE_ID.matches(providerPaymentId)

    override fun confirmDeclineCategory(providerCode: String?): ConfirmDeclineCategory =
        if (providerCode?.startsWith("LIMIT_") == true) ConfirmDeclineCategory.LIMIT_OR_BALANCE else ConfirmDeclineCategory.OTHER

    override fun confirm(request: PaymentConfirmRequest): PaymentOperationResult {
        val body = buildMap<String, Any> {
            put("method", METHOD)
            put("transactionId", request.providerPaymentId)
            put("merchantId", properties.merchantId)
            put("amount", request.amount.amount)
            request.merchantReferenceId?.let { put("orderId", it) }
        }
        val answer = success(post(CONFIRM_PATH, body, properties.confirmTimeout, "payment.danal.confirm", confirmMapper), CONFIRM_PATH, definitiveAllowed = true)
        if (answer.text("transactionId") != request.providerPaymentId) throw unreadable(CONFIRM_PATH)
        return PaymentOperationResult(
            provider = providerId,
            providerPaymentId = request.providerPaymentId,
            status = PaymentOperationStatus.CONFIRMED,
            amount = request.amount,
            trace = ProviderTrace(provider = providerId, providerOperationId = request.providerPaymentId, rawCode = SUCCESS),
        )
    }

    override fun refund(request: PaymentRefundRequest): PaymentOperationResult =
        cancelPart(request.providerPaymentId, request.amount.amount, request.reason)

    /** 금액 없는 취소(= 남은 전부)는 보내지 않는다 - 남은 금액을 물어볼 조회가 없다. */
    override fun cancel(request: PaymentCancelRequest): PaymentOperationResult {
        val amount = requireNotNull(request.amount) { "Danal cancel needs an amount: there is no lookup to learn what is left" }
        return cancelPart(request.providerPaymentId, amount.amount, request.reason)
    }

    private fun cancelPart(transactionId: String, amount: Long, reason: String?): PaymentOperationResult {
        val body = buildMap<String, Any> {
            put("method", METHOD)
            put("transactionId", transactionId)
            put("merchantId", properties.merchantId)
            put("amount", amount.toString())
            put("cancelType", PARTIAL)
            put("cancelRequester", CANCEL_REQUESTER)
            reason?.takeIf { it.isNotBlank() }?.let { put("cancelReason", it.take(255)) } // 문서 상한 255자
        }
        val answer = success(post(CANCEL_PATH, body, properties.refundTimeout, "payment.danal.cancel", cancelMapper), CANCEL_PATH, definitiveAllowed = false)
        // 취소 응답의 transactionId 는 원거래가 아니라 새 취소 거래의 번호다
        val cancelId = answer.text("transactionId") ?: throw unreadable(CANCEL_PATH)
        return PaymentOperationResult(
            provider = providerId,
            providerPaymentId = transactionId,
            status = PaymentOperationStatus.REFUNDED,
            amount = null,
            trace = ProviderTrace(provider = providerId, providerOperationId = cancelId, rawCode = SUCCESS),
        )
    }

    override fun checkout(order: CheckoutOrder): CheckoutInstruction = CheckoutInstruction(
        provider = providerId,
        kind = CHECKOUT_KIND,
        testMode = properties.testMode,
        orderId = order.orderId,
        orderName = order.orderName,
        amount = order.amount,
        clientKey = properties.clientKey,
        attributes = mapOf("method" to METHOD),
    )

    override fun canOpenCheckout(): Boolean = properties.clientKey.isNotBlank()

    private fun post(path: String, body: Map<String, Any>, timeout: Duration, tag: String, errors: DanalErrorMapper): String? =
        httpClient.post(clientName = properties.clientName, path = path, body = body, responseType = String::class.java) {
            baseUrl(properties.resolvedBaseUrl)
            header(HttpHeaders.AUTHORIZATION, authorization)
            timeout(timeout)
            loggingTag(tag)
            errorMapper(errors)
        }.block()

    /** 200 의 본문. `code` 가 `SUCCESS` 가 아니면 거절 접두어일 때만(그리고 [definitiveAllowed] 일 때만) 확정, 그 밖은 모름. */
    private fun success(text: String?, path: String, definitiveAllowed: Boolean): JsonNode {
        val root = try {
            text?.let { mapper.readTree(it) }?.takeIf { it.isObject }
        } catch (_: Exception) {
            null
        } ?: throw unreadable(path)
        val code = root.text("code")
        if (code == SUCCESS) return root
        val definitive = definitiveAllowed && DanalErrorMapper.isRefusal(code)
        throw DanalErrorMapper.answered(providerId, properties.clientName, uriOf(path), code, definitive)
    }

    private fun unreadable(path: String) = DanalErrorMapper.answered(providerId, properties.clientName, uriOf(path), null, definitive = false)

    private fun uriOf(path: String): URI = URI.create(properties.resolvedBaseUrl + path)

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.asString()?.takeIf { it.isNotBlank() }

    companion object {
        private const val CONFIRM_PATH = "/payments/confirm"
        private const val CANCEL_PATH = "/payments/cancel"
        private const val METHOD = "CARD"
        private const val SUCCESS = "SUCCESS"
        private const val PARTIAL = "P"
        private const val CANCEL_REQUESTER = "MERCHANT"
        private const val CHECKOUT_KIND = "DANAL_CHECKOUT"
        private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,32}$")
    }
}
