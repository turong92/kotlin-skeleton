package dev.sumin.skeleton.payment

import dev.sumin.skeleton.common.ErrorCode
import org.springframework.http.HttpStatus

enum class PaymentErrorCode(
    override val code: String,
    override val status: HttpStatus,
    override val title: String,
    override val defaultDetail: String? = null,
) : ErrorCode {
    PROVIDER_NOT_FOUND(
        code = "PAYMENT.PROVIDER_NOT_FOUND",
        status = HttpStatus.BAD_REQUEST,
        title = "Payment provider not found",
    ),
    ROUTING_FAILED(
        code = "PAYMENT.ROUTING_FAILED",
        status = HttpStatus.BAD_REQUEST,
        title = "Payment provider routing failed",
    ),
    PROVIDER_ERROR(
        code = "PAYMENT.PROVIDER_ERROR",
        status = HttpStatus.BAD_GATEWAY,
        title = "Payment provider error",
    ),
    CAPABILITY_UNSUPPORTED(
        code = "PAYMENT.CAPABILITY_UNSUPPORTED",
        status = HttpStatus.BAD_REQUEST,
        title = "Payment provider capability unsupported",
    ),
    WEBHOOK_REJECTED(
        code = "PAYMENT.WEBHOOK_REJECTED",
        status = HttpStatus.UNAUTHORIZED,
        title = "Payment webhook rejected",
    ),
    WEBHOOK_NOT_FOUND(
        code = "PAYMENT.WEBHOOK_NOT_FOUND",
        status = HttpStatus.NOT_FOUND,
        title = "Payment webhook address not found",
    ),
    WEBHOOK_TOO_LARGE(
        code = "PAYMENT.WEBHOOK_TOO_LARGE",
        status = HttpStatus.CONTENT_TOO_LARGE,
        title = "Payment webhook body too large",
    ),
    WEBHOOK_EVENT_NOT_FOUND(
        code = "PAYMENT.WEBHOOK_EVENT_NOT_FOUND",
        status = HttpStatus.NOT_FOUND,
        title = "Payment webhook event not found",
    ),
    ORDER_NOT_FOUND(
        code = "PAYMENT.ORDER_NOT_FOUND",
        status = HttpStatus.NOT_FOUND,
        title = "Payment order not found",
    ),
    ITEM_NOT_PURCHASABLE(
        code = "PAYMENT.ITEM_NOT_PURCHASABLE",
        status = HttpStatus.UNPROCESSABLE_ENTITY,
        title = "Item not purchasable",
    ),
    IDEMPOTENCY_CONFLICT(
        code = "PAYMENT.IDEMPOTENCY_CONFLICT",
        status = HttpStatus.CONFLICT,
        title = "Idempotency key reused with a different request",
    ),
    AMOUNT_MISMATCH(
        code = "PAYMENT.AMOUNT_MISMATCH",
        status = HttpStatus.BAD_REQUEST,
        title = "Payment amount mismatch",
    ),
    ORDER_NOT_PAYABLE(
        code = "PAYMENT.ORDER_NOT_PAYABLE",
        status = HttpStatus.CONFLICT,
        title = "Payment order cannot be paid",
    ),
    OPEN_ORDER_EXISTS(
        code = "PAYMENT.OPEN_ORDER_EXISTS",
        status = HttpStatus.CONFLICT,
        title = "An open order for this item already exists",
    ),
    ORDER_CONFIRMING(
        code = "PAYMENT.ORDER_CONFIRMING",
        status = HttpStatus.CONFLICT,
        title = "A payment for this item is being confirmed",
    ),
    MODE_MISMATCH(
        code = "PAYMENT.MODE_MISMATCH",
        status = HttpStatus.CONFLICT,
        title = "Payment mode mismatch",
    ),
    DECLINED(
        code = "PAYMENT.DECLINED",
        status = HttpStatus.PAYMENT_REQUIRED,
        title = "Payment declined",
    ),
    REFUND_NOT_FOUND(
        code = "PAYMENT.REFUND_NOT_FOUND",
        status = HttpStatus.NOT_FOUND,
        title = "Payment refund not found",
    ),
    ORDER_NOT_CLOSABLE(
        code = "PAYMENT.ORDER_NOT_CLOSABLE",
        status = HttpStatus.CONFLICT,
        title = "The order cannot be closed",
    ),
    ORDER_CLOSE_NEEDS_CONFIRMATION(
        code = "PAYMENT.ORDER_CLOSE_NEEDS_CONFIRMATION",
        status = HttpStatus.CONFLICT,
        title = "Check the payment at the provider first",
    ),
    REFUND_NOT_ALLOWED(
        code = "PAYMENT.REFUND_NOT_ALLOWED",
        status = HttpStatus.CONFLICT,
        title = "Refund not allowed",
    ),
    REFUND_IN_PROGRESS(
        code = "PAYMENT.REFUND_IN_PROGRESS",
        status = HttpStatus.CONFLICT,
        title = "Another refund is open",
    ),
    REFUND_AMOUNT_EXCEEDED(
        code = "PAYMENT.REFUND_AMOUNT_EXCEEDED",
        status = HttpStatus.BAD_REQUEST,
        title = "Refund amount exceeds the refundable amount",
    ),
    REFUND_STALE_VIEW(
        code = "PAYMENT.REFUND_STALE_VIEW",
        status = HttpStatus.CONFLICT,
        title = "The order changed since the screen was loaded",
    ),
    MANUAL_AMOUNT_MISMATCH(
        code = "PAYMENT.MANUAL_AMOUNT_MISMATCH",
        status = HttpStatus.CONFLICT,
        title = "The amount does not match the ledger",
    ),
    REFUND_UNSUPPORTED(
        code = "PAYMENT.REFUND_UNSUPPORTED",
        status = HttpStatus.CONFLICT,
        title = "The payment provider cannot refund from the server",
    ),
    REFUND_DECLINED(
        code = "PAYMENT.REFUND_DECLINED",
        status = HttpStatus.PAYMENT_REQUIRED,
        title = "Refund declined",
    ),
    PROVIDER_PAYMENT_NOT_FOUND(
        code = "PAYMENT.PROVIDER_PAYMENT_NOT_FOUND",
        status = HttpStatus.NOT_FOUND,
        title = "The payment provider does not know this payment",
    ),
    SUBSCRIPTION_NOT_FOUND(
        code = "PAYMENT.SUBSCRIPTION_NOT_FOUND",
        status = HttpStatus.NOT_FOUND,
        title = "Subscription not found",
    ),
    ALREADY_SUBSCRIBED(
        code = "PAYMENT.ALREADY_SUBSCRIBED",
        status = HttpStatus.CONFLICT,
        title = "Already subscribed",
    ),
    SUBSCRIPTION_NOT_ACTIVATABLE(
        code = "PAYMENT.SUBSCRIPTION_NOT_ACTIVATABLE",
        status = HttpStatus.CONFLICT,
        title = "Subscription cannot be started",
    ),
    SUBSCRIPTION_NOT_CANCELABLE(
        code = "PAYMENT.SUBSCRIPTION_NOT_CANCELABLE",
        status = HttpStatus.CONFLICT,
        title = "Subscription cannot be canceled",
    ),
    SUBSCRIPTION_CANCEL_NOT_ALLOWED(
        code = "PAYMENT.SUBSCRIPTION_CANCEL_NOT_ALLOWED",
        status = HttpStatus.CONFLICT,
        title = "The subscription cannot be canceled now",
    ),
    SUBSCRIPTION_MANAGED_BY_STORE(
        code = "PAYMENT.SUBSCRIPTION_MANAGED_BY_STORE",
        status = HttpStatus.CONFLICT,
        title = "The subscription is managed by the app store",
    ),
    SUBSCRIPTION_CHARGE_IN_PROGRESS(
        code = "PAYMENT.SUBSCRIPTION_CHARGE_IN_PROGRESS",
        status = HttpStatus.CONFLICT,
        title = "A charge for this subscription is in progress",
    ),
    PLAN_CHANGE_NOT_ALLOWED(
        code = "PAYMENT.PLAN_CHANGE_NOT_ALLOWED",
        status = HttpStatus.CONFLICT,
        title = "The plan cannot be changed",
    ),
    PLAN_CHANGE_DOWNGRADE_UNSUPPORTED(
        code = "PAYMENT.PLAN_CHANGE_DOWNGRADE_UNSUPPORTED",
        status = HttpStatus.CONFLICT,
        title = "This payment provider does not support lowering a plan",
    ),
    PLAN_CHANGE_CHARGE_CHANGED(
        code = "PAYMENT.PLAN_CHANGE_CHARGE_CHANGED",
        status = HttpStatus.CONFLICT,
        title = "The charge for the plan change changed",
    ),
    DISCOUNT_NOT_APPLICABLE(
        code = "PAYMENT.DISCOUNT_NOT_APPLICABLE",
        status = HttpStatus.BAD_REQUEST,
        title = "The discount does not apply to this purchase",
    ),
    DISCOUNT_UNAVAILABLE(
        code = "PAYMENT.DISCOUNT_UNAVAILABLE",
        status = HttpStatus.CONFLICT,
        title = "The discount is not available any more",
    ),
    DISCOUNT_NOT_SUPPORTED(
        code = "PAYMENT.DISCOUNT_NOT_SUPPORTED",
        status = HttpStatus.BAD_REQUEST,
        title = "The payment provider of this purchase does not take discounts",
    ),
    DISCOUNT_BELOW_MINIMUM(
        code = "PAYMENT.DISCOUNT_BELOW_MINIMUM",
        status = HttpStatus.BAD_REQUEST,
        title = "The amount after the discount is below what the payment provider can charge",
    ),
    NOTHING_TO_REFUND(
        code = "PAYMENT.NOTHING_TO_REFUND",
        status = HttpStatus.CONFLICT,
        title = "No money was paid to a payment provider for this order",
    ),
    UNAVAILABLE(
        code = "PAYMENT.UNAVAILABLE",
        status = HttpStatus.SERVICE_UNAVAILABLE,
        title = "Payment unavailable",
    ),
}
