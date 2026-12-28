package dev.sumin.skeleton.payment.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.CursorResponse
import dev.sumin.skeleton.common.DataResponse
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.openapi.ApiEnvelopeType
import dev.sumin.skeleton.common.openapi.ApiResponseEnvelope
import dev.sumin.skeleton.payment.OperatorOrderQuery
import dev.sumin.skeleton.payment.PaymentManualResolutions
import dev.sumin.skeleton.payment.PaymentOrderStatus
import dev.sumin.skeleton.payment.PaymentSettlement
import dev.sumin.skeleton.payment.PaymentPermissions
import dev.sumin.skeleton.payment.PaymentQueries
import dev.sumin.skeleton.payment.PaymentRefund
import dev.sumin.skeleton.payment.PaymentRefundStatus
import dev.sumin.skeleton.payment.PaymentRefunds
import dev.sumin.skeleton.payment.PaymentWebhookInbox
import dev.sumin.skeleton.payment.PaymentWebhookStatus
import dev.sumin.skeleton.payment.RefundOutcome
import dev.sumin.skeleton.payment.web.PaymentOperatorInterceptor.Companion.OPERATOR_ATTRIBUTE
import dev.sumin.skeleton.payment.web.PaymentRequests.idempotencyKey
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.method.HandlerMethod
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.HandlerMapping
import tools.jackson.databind.JsonNode

/**
 * 결제 운영자 경로(`skeleton.payment.admin.enabled=true` 일 때만 — 꺼져 있으면 경로가 없어 404). 접근 규칙(권한 없음 403 · 익명 401 — 핸들러마다 [OperatorPermission] 하나)은 핸들러가 아니라 [PaymentOperatorInterceptor] 가 걸고, 인터셉터가 안 걸린 조립에서는 [requireOperator] 가 같은 표로 다시 판정한다 — 핸들러는 운영자 id 가 필요할 때 인터셉터가 실은 값을 `@RequestAttribute` 로 받는다.
 * **`@Transactional` 없음**: 환불 · 승인 · 맞추기 · 웹훅 다시 처리는 결제사를 부르거나 작업을 넣는 입구라 바깥 트랜잭션 안에서 부르면 서비스가 던진다.
 *
 * 환불 · 승인 경로의 `PAYMENT.*` 오류는 **이 호출이 `PENDING` 줄을 남기지 않았을 때만** 낸다 — 선점 전에 결제사를 못 찾는 실패는 서비스의 환불 전 확인 구간이 `503 UNAVAILABLE`("보내지 않았다")로 옮긴다.
 */
@RestController
@RequestMapping("\${skeleton.payment.admin.base-path:/api/v1/admin/payments}")
@Tag(name = "Payment admin")
class PaymentAdminController(
    private val queries: PaymentQueries,
    private val refunds: PaymentRefunds,
    private val inbox: PaymentWebhookInbox,
    private val callers: PaymentCallers,
    private val manual: PaymentManualResolutions,
) {
    /**
     * 두 번째 잠금 — 인터셉터가 안 걸린 조립에서도 **모든 핸들러**가 자기 [OperatorPermission] 으로 다시 판정된다(익명 `401` · 권한 없음 `403` · 권한을 말하지 않은 핸들러 `403`). `@ModelAttribute` 메서드는 핸들러의 인자(본문 · 쿼리)를 읽기 전에 돈다.
     * 통과하면 운영자 id 를 요청 속성에 싣는다(누가 미리 실어 둔 값은 덮어쓴다).
     * **`final`** — kotlin-spring(allopen)이 `@RestController` 의 멤버를 열어 두므로, 앱이 이 컨트롤러를 상속해 이 메서드를 재정의하면 둘째 잠금이 꺼질 수 있다.
     */
    @ModelAttribute
    final fun requireOperator(request: HttpServletRequest) {
        val handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) as? HandlerMethod
            ?: throw ApplicationException("Operator permission required", PlatformErrorCode.FORBIDDEN)
        request.setAttribute(OPERATOR_ATTRIBUTE, callers.operator(request.userPrincipal as? Authentication, handler))
    }

    @Operation(
        summary = "Payments, newest first (operator)",
        description = "status · accountId filter; q is the exact order id or provider payment number; review=true lists what needs a person: rows with a review reason plus derived ones " +
            "(STALE_CONFIRMING, STALE_REFUND, unfulfilled paid, unapplied refund). Erased accounts' rows are hidden unless includeErased=true, a q lookup or review=true.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.CURSOR, value = AdminOrderResponse::class)
    @OperatorPermission(PaymentPermissions.READ)
    @GetMapping("/orders")
    fun orders(
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) accountId: String?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) review: Boolean?,
        @RequestParam(required = false) includeErased: Boolean?,
        @RequestParam(required = false) settlement: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) size: Int?,
    ): CursorResponse<AdminOrderResponse> {
        val page = queries.operatorOrders(
            OperatorOrderQuery(
                status = enumParam<PaymentOrderStatus>("status", status), accountId = accountId?.takeIf { it.isNotBlank() }, q = q, review = review == true,
                includeErased = includeErased == true, settlement = enumParam<PaymentSettlement>("settlement", settlement), before = PaymentCursors.order(cursor), size = PaymentRequests.size(size),
            ),
        )
        return Response.cursor(page.values.map(AdminOrderResponse::of), page.next?.let(PaymentCursors::order))
    }

    @Operation(summary = "One payment with refunds and history, oldest first (operator)")
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminOrderDetailResponse::class)
    @OperatorPermission(PaymentPermissions.READ)
    @GetMapping("/orders/{id}")
    fun order(@PathVariable id: String): DataResponse<AdminOrderDetailResponse> = Response.ok(AdminOrderDetailResponse.of(queries.operatorOrder(id)))

    @Operation(
        summary = "Refund now (operator)",
        description = "200 SUCCEEDED · 202 PENDING (the provider has not answered — a job settles it). The same Idempotency-Key again returns that line as it is now (200, even FAILED) without asking the provider. " +
            "Optional expectedRefundable (the refundable amount the screen showed before this refund: paid minus already refunded) and customerId (the order's account the screen showed): when either differs from the ledger, nothing is sent (409 REFUND_STALE_VIEW). " +
            "402 REFUND_DECLINED (data.category, data.providerCode) · 409 REFUND_IN_PROGRESS / REFUND_NOT_ALLOWED / REFUND_STALE_VIEW / MODE_MISMATCH / IDEMPOTENCY_CONFLICT · 400 REFUND_AMOUNT_EXCEEDED, or VALIDATION_FAILED for an amount of 0 or less · 503 UNAVAILABLE when nothing was sent.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminRefundResponse::class)
    @OperatorPermission(PaymentPermissions.REFUND)
    @PostMapping("/orders/{id}/refunds")
    fun refund(
        @RequestAttribute(OPERATOR_ATTRIBUTE) operator: String,
        @PathVariable id: String,
        @Parameter(name = "Idempotency-Key", required = true) @RequestHeader(name = "Idempotency-Key", required = false) key: String?,
        @RequestBody body: JsonNode,
    ): ResponseEntity<DataResponse<AdminRefundResponse>> {
        val reason = PaymentRequests.text(body["reasonCode"], "reasonCode", 40)
        val amount = PaymentRequests.wholeNumber(body["amount"], "amount")
        val endSubscription = PaymentRequests.flag(body["endSubscription"], "endSubscription", default = true)
        // 예전 이름으로 보낸 화면은 낡은 화면 검사 없이 나가지 않게 400 — 조용히 무시하면 검사를 건너뛴 환불이 나간다
        if (body.has("expectedRemaining")) throw FieldValidationException("expectedRemaining", "Unsupported", "expectedRemaining was renamed to expectedRefundable")
        val expectedRefundable = PaymentRequests.wholeNumber(body["expectedRefundable"], "expectedRefundable")
        val customerId = body["customerId"]?.takeUnless { it.isNull || it.isMissingNode }?.let { PaymentRequests.text(it, "customerId", 64) }
        val idempotency = idempotencyKey(key)
        return outcome(refunds.refund(operator, id, reason, amount, idempotency, endSubscription, expectedRefundable, customerId))
    }

    @Operation(summary = "Refund requests, newest first (operator)", description = "status defaults to REQUESTED.")
    @ApiResponseEnvelope(type = ApiEnvelopeType.CURSOR, value = AdminRefundResponse::class)
    @OperatorPermission(PaymentPermissions.READ)
    @GetMapping("/refunds")
    fun refundList(
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) size: Int?,
    ): CursorResponse<AdminRefundResponse> {
        val page = queries.operatorRefunds(enumParam<PaymentRefundStatus>("status", status) ?: PaymentRefundStatus.REQUESTED, PaymentCursors.refund(cursor), PaymentRequests.size(size))
        return Response.cursor(page.values.map { AdminRefundResponse.of(it, page.orders[it.orderId]) }, page.next?.let(PaymentCursors::refund))
    }

    @Operation(
        summary = "Approve a refund request, optionally with a corrected amount (operator)",
        description = "Optional body { amount, endSubscription } (amount in the smallest unit; endSubscription defaults to true): without amount the requested amount is refunded; with it 0 < amount <= min(requested, refundable) or 400 REFUND_AMOUNT_EXCEEDED before the provider is called. " +
            "endSubscription=false refunds without ending the subscription when a subscription charge is refunded in full. " +
            "The provider gets the corrected amount; the line shows it as amount and keeps the first one as requestedAmount. Same answers as refunding directly. No Idempotency-Key: the line's state is the guard — a second approval is 409 REFUND_NOT_ALLOWED.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminRefundResponse::class)
    @OperatorPermission(PaymentPermissions.REFUND)
    @PostMapping("/refunds/{id}/approve")
    fun approve(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String, @RequestBody(required = false) body: JsonNode?): ResponseEntity<DataResponse<AdminRefundResponse>> =
        outcome(refunds.approve(operator, id, PaymentRequests.wholeNumber(body?.get("amount"), "amount"), PaymentRequests.flag(body?.get("endSubscription"), "endSubscription", default = true)))

    @Operation(summary = "Reject a refund request (operator)", description = "Only a REQUESTED line; an already decided one is 409 REFUND_NOT_ALLOWED.")
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminRefundResponse::class)
    @OperatorPermission(PaymentPermissions.REFUND)
    @PostMapping("/refunds/{id}/reject")
    fun reject(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String): DataResponse<AdminRefundResponse> =
        Response.ok(refundResponse(refunds.reject(operator, id)))

    @Operation(summary = "Match the ledger with the provider (operator)", description = "Asks the provider and converges; returns the updated order. 404 PROVIDER_PAYMENT_NOT_FOUND when the provider does not know the payment (the ledger is left as it was) · 400 CAPABILITY_UNSUPPORTED · 409 MODE_MISMATCH · 502 PROVIDER_ERROR · 503 UNAVAILABLE.")
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminOrderResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/orders/{id}/sync")
    fun sync(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String): DataResponse<AdminOrderResponse> {
        val order = refunds.sync(operator, id)
        return Response.ok(AdminOrderResponse.of(queries.operatorView(order)))
    }

    @Operation(
        summary = "Close a stuck subscription charge as not paid (operator)",
        description = "For a subscription charge the provider never answered (CONFIRMING). It asks the provider once more first: a payment that is found paid is settled as PAID and not closed; " +
            "otherwise the order becomes FAILED (OPERATOR_CLOSED, with the operator on the history) and the subscription's seat is freed. A provider that cannot be asked by order number (KakaoPay) cannot say a keyless order has no payment: " +
            "optional body { confirmedAtProvider: true } says the operator checked in the provider's own console - without it that case is 409 ORDER_CLOSE_NEEDS_CONFIRMATION and nothing is closed. 409 ORDER_NOT_CLOSABLE for any other order or while the provider is still processing · " +
            "404 · 409 MODE_MISMATCH · 502 PROVIDER_ERROR · 503 UNAVAILABLE (nothing is closed when the provider cannot be asked).",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminOrderResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/orders/{id}/close")
    fun closeStuckCharge(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String, @RequestBody(required = false) body: JsonNode?): DataResponse<AdminOrderResponse> =
        Response.ok(
            AdminOrderResponse.of(
                queries.operatorView(refunds.closeStuckSubscriptionCharge(operator, id, PaymentRequests.flag(body?.get("confirmedAtProvider"), "confirmedAtProvider", default = false))),
            ),
        )

    @Operation(
        summary = "Resolve an unanswered payment as paid, by hand (operator)",
        description = "Only for a provider that cannot be looked up, on an order left CONFIRMING with CONFIRM_UNRESOLVED. Nothing is sent to the provider - the ledger records what the operator saw in the provider's console. " +
            "Body { paidAmount, providerPaymentId (required when the ledger has no payment key), confirmedAtProvider: true }. 409 ORDER_CLOSE_NEEDS_CONFIRMATION without the confirmation · " +
            "409 MANUAL_AMOUNT_MISMATCH when paidAmount is not the order amount · 409 ORDER_NOT_CLOSABLE for a provider that can be looked up (sync instead), any other order state, or a payment key other than the ledger's · 404.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminOrderResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/orders/{id}/resolve-paid")
    fun resolvePaid(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String, @RequestBody body: JsonNode): DataResponse<AdminOrderResponse> {
        val amount = PaymentRequests.wholeNumber(body["paidAmount"], "paidAmount") ?: throw FieldValidationException("paidAmount", "Required", "paidAmount is required")
        val paymentKey = body["providerPaymentId"]?.takeUnless { it.isNull || it.isMissingNode }?.let { PaymentRequests.text(it, "providerPaymentId", 200) }
        return Response.ok(AdminOrderResponse.of(queries.operatorView(manual.resolvePaid(operator, id, amount, paymentKey, confirmed(body)))))
    }

    @Operation(
        summary = "Resolve an unanswered payment as not paid, by hand (operator)",
        description = "Same conditions as resolve-paid. The order becomes FAILED (OPERATOR_CLOSED). Body { confirmedAtProvider: true }. 409 ORDER_CLOSE_NEEDS_CONFIRMATION · 409 ORDER_NOT_CLOSABLE · 404.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminOrderResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/orders/{id}/resolve-unpaid")
    fun resolveUnpaid(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String, @RequestBody body: JsonNode): DataResponse<AdminOrderResponse> =
        Response.ok(AdminOrderResponse.of(queries.operatorView(manual.resolveUnpaid(operator, id, confirmed(body)))))

    @Operation(
        summary = "Clear a leftover refund flag by hand (operator)",
        description = "Only for a provider that cannot be looked up, on an order flagged REFUND_MISMATCH whose refund lines are all closed (a webhook or a late answer closed them after the flag) and reviewed. " +
            "Clears the flag so the next refund can go; a reason the flag held back is raised again. Body { confirmedAtProvider: true }. 409 ORDER_CLOSE_NEEDS_CONFIRMATION · 409 ORDER_NOT_CLOSABLE (a provider that can be looked up, an open or unreviewed line, no such flag) · 404.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminOrderResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/orders/{id}/clear-refund-review")
    fun clearRefundReview(@RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String, @RequestBody body: JsonNode): DataResponse<AdminOrderResponse> =
        Response.ok(AdminOrderResponse.of(queries.operatorView(manual.clearRefundReview(operator, id, confirmed(body)))))

    @Operation(
        summary = "Resolve an unknown refund line by hand (operator)",
        description = "Only for a provider that cannot be looked up (a switched-off provider is refused: switch it back on and sync), on a PENDING line sent at least refund.settle-delay ago " +
            "(the settle task has given up on it, whatever reason holds the order's review flag). Nothing is sent to the provider. " +
            "Body { succeeded, providerRefundId, confirmedAtProvider: true }: succeeded counts the line once (SUCCEEDED), needs payment.refund as well as payment.operate (403) and the provider's refund id (400 without it), otherwise it closes as FAILED (NOT_APPLIED). The order's flag clears when no other line is open or unreviewed. " +
            "409 ORDER_CLOSE_NEEDS_CONFIRMATION · 409 REFUND_NOT_ALLOWED for a provider that can be looked up, a line that is not waiting for a person (also the second time) or a provider refund id already on another line · 409 MANUAL_AMOUNT_MISMATCH · 404 REFUND_NOT_FOUND.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminRefundResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/refunds/{id}/resolve")
    fun resolveRefund(
        @RequestAttribute(OPERATOR_ATTRIBUTE) operator: String, @PathVariable id: String, @RequestBody body: JsonNode, request: HttpServletRequest,
    ): ResponseEntity<DataResponse<AdminRefundResponse>> {
        val succeeded = body["succeeded"]?.takeUnless { it.isNull || it.isMissingNode }?.let { PaymentRequests.flag(it, "succeeded", default = false) }
            ?: throw FieldValidationException("succeeded", "Required", "succeeded is required")
        // 이뤄졌다고 닫으면 환불을 세고 회수 작업을 넣는다 — record-refund 와 같은 환불 권한도 있어야 한다
        if (succeeded) callers.require(request.userPrincipal as? Authentication, PaymentPermissions.REFUND)
        val refundKey = body["providerRefundId"]?.takeUnless { it.isNull || it.isMissingNode }?.let { PaymentRequests.text(it, "providerRefundId", 200) }
        return outcome(manual.resolveRefund(operator, id, succeeded, refundKey, confirmed(body)))
    }

    @Operation(
        summary = "Record a refund made in the provider's console (operator)",
        description = "Only for a provider that cannot be looked up. Writes a SUCCEEDED line with origin PROVIDER and counts it on the order; nothing is sent to the provider. The same Idempotency-Key again returns that line. " +
            "Body { reasonCode, amount, providerRefundId, confirmedAtProvider: true }. 409 ORDER_CLOSE_NEEDS_CONFIRMATION · 409 MANUAL_AMOUNT_MISMATCH when the amount is more than the ledger has left · " +
            "409 REFUND_NOT_ALLOWED (provider that can be looked up, order not paid, providerRefundId already in the ledger) / REFUND_IN_PROGRESS / IDEMPOTENCY_CONFLICT · 400 VALIDATION_FAILED · 404.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = AdminRefundResponse::class)
    @OperatorPermission(PaymentPermissions.REFUND)
    @PostMapping("/orders/{id}/record-refund")
    fun recordRefund(
        @RequestAttribute(OPERATOR_ATTRIBUTE) operator: String,
        @PathVariable id: String,
        @Parameter(name = "Idempotency-Key", required = true) @RequestHeader(name = "Idempotency-Key", required = false) key: String?,
        @RequestBody body: JsonNode,
    ): ResponseEntity<DataResponse<AdminRefundResponse>> {
        val reason = PaymentRequests.text(body["reasonCode"], "reasonCode", 40)
        val amount = PaymentRequests.wholeNumber(body["amount"], "amount") ?: throw FieldValidationException("amount", "Required", "amount is required")
        val refundKey = PaymentRequests.text(body["providerRefundId"], "providerRefundId", 200)
        return outcome(manual.recordProviderRefund(operator, id, reason, amount, refundKey, idempotencyKey(key), confirmed(body)))
    }

    private fun confirmed(body: JsonNode): Boolean = PaymentRequests.flag(body["confirmedAtProvider"], "confirmedAtProvider", default = false)

    @Operation(
        summary = "Webhook inbox, newest first (operator)",
        description = "No body is shown. A row with resourceType LIMIT_MARKER / eventType LIMIT_REACHED means this order's webhooks hit the per-order window limit and were deferred to one lookup at the end of the window. " +
            "Without status the list is by id; with a status it is by received time.",
    )
    @ApiResponseEnvelope(type = ApiEnvelopeType.CURSOR, value = WebhookEventResponse::class)
    @OperatorPermission(PaymentPermissions.READ)
    @GetMapping("/webhook-events")
    fun webhookEvents(
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) size: Int?,
    ): CursorResponse<WebhookEventResponse> {
        val page = inbox.list(enumParam<PaymentWebhookStatus>("status", status), PaymentCursors.webhook(cursor), PaymentRequests.size(size))
        return Response.cursor(page.values.map(WebhookEventResponse::of), page.next?.let(PaymentCursors::webhook))
    }

    @Operation(summary = "Process a webhook row again (operator)", description = "A row that is already PROCESSED comes back as it is (200, nothing happens). 404 WEBHOOK_EVENT_NOT_FOUND.")
    @ApiResponseEnvelope(type = ApiEnvelopeType.VALUE, value = WebhookEventResponse::class)
    @OperatorPermission(PaymentPermissions.OPERATE)
    @PostMapping("/webhook-events/{id}/retry")
    fun retry(@PathVariable id: Long): DataResponse<WebhookEventResponse> = Response.ok(WebhookEventResponse.of(inbox.retry(id)))

    /** 200 = 끝났거나 닫힌 줄(재전송의 FAILED · REJECTED 포함), 202 = 결제사의 답을 모른다(`PENDING`). */
    private fun outcome(outcome: RefundOutcome): ResponseEntity<DataResponse<AdminRefundResponse>> {
        val response = Response.ok(AdminRefundResponse.of(outcome.refund, queries.refundInfo(outcome.order)))
        return if (outcome.refund.status == PaymentRefundStatus.PENDING) ResponseEntity.accepted().body(response) else ResponseEntity.ok(response)
    }

    private fun refundResponse(refund: PaymentRefund): AdminRefundResponse =
        AdminRefundResponse.of(refund, queries.refundInfo(queries.operatorOrder(refund.orderId).view.order))

    private inline fun <reified E : Enum<E>> enumParam(name: String, value: String?): E? {
        if (value.isNullOrBlank()) return null
        return enumValues<E>().firstOrNull { it.name == value } ?: throw FieldValidationException(name, "Pattern", "$name is not one of ${enumValues<E>().joinToString { it.name }}")
    }
}
