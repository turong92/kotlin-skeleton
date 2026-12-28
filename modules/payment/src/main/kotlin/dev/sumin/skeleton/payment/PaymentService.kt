package dev.sumin.skeleton.payment

import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory

/**
 * 장부 없이 결제사를 바로 부르는 옛 경로 — 락 · 중복 막기가 없어 같은 요청이 두 번 오면 두 번 결제 · 환불된다.
 * 장부 없는 조립 호환으로만 남아 있고 다음 큰 판에서 지운다. [ledgerPresent] 이면(장부가 같이 조립됨) 첫 호출에 경고 한 줄만 낸다 — 동작은 그대로.
 */
@Deprecated("이중 결제·환불 보호가 없다 — 장부(payment-jdbc)의 PaymentOrders · PaymentRefunds 를 쓴다")
class PaymentService(
    private val router: PaymentProviderRouter,
    private val failureHandlers: List<PaymentFailureHandler> = emptyList(),
    private val ledgerPresent: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val warned = AtomicBoolean(false)

    fun confirm(request: PaymentConfirmRequest): PaymentOperationResult {
        warnIfLedgerBypassed()
        val provider = router.resolve(
            provider = request.provider,
            amount = request.amount,
            country = request.country,
        )
        return execute(
            eventFactory = { error ->
                PaymentFailureEvent(
                    operation = PaymentOperation.CONFIRM,
                    provider = provider.providerId,
                    providerPaymentId = request.providerPaymentId,
                    amount = request.amount,
                    country = request.country,
                    merchantReferenceId = request.merchantReferenceId,
                    idempotencyKey = request.idempotencyKey,
                    exception = error,
                )
            },
        ) {
            provider.confirm(request)
        }
    }

    fun cancel(request: PaymentCancelRequest): PaymentOperationResult {
        warnIfLedgerBypassed()
        val provider = router.resolve(
            provider = request.provider,
            amount = request.amount,
            country = request.country,
        )
        return execute(
            eventFactory = { error ->
                PaymentFailureEvent(
                    operation = PaymentOperation.CANCEL,
                    provider = provider.providerId,
                    providerPaymentId = request.providerPaymentId,
                    amount = request.amount,
                    country = request.country,
                    reason = request.reason,
                    idempotencyKey = request.idempotencyKey,
                    exception = error,
                )
            },
        ) {
            provider.cancel(request)
        }
    }

    fun refund(request: PaymentRefundRequest): PaymentOperationResult {
        warnIfLedgerBypassed()
        val provider = router.resolve(
            provider = request.provider,
            amount = request.amount,
            country = request.country,
        )
        return execute(
            eventFactory = { error ->
                PaymentFailureEvent(
                    operation = PaymentOperation.REFUND,
                    provider = provider.providerId,
                    providerPaymentId = request.providerPaymentId,
                    amount = request.amount,
                    country = request.country,
                    reason = request.reason,
                    idempotencyKey = request.idempotencyKey,
                    exception = error,
                )
            },
        ) {
            provider.refund(request)
        }
    }

    private fun warnIfLedgerBypassed() {
        if (ledgerPresent && warned.compareAndSet(false, true)) {
            log.warn("PaymentService is deprecated and bypasses the payment ledger (no lock, no dedupe: a repeated call charges or refunds twice); use PaymentOrders / PaymentRefunds")
        }
    }

    private fun execute(
        eventFactory: (Exception) -> PaymentFailureEvent,
        action: () -> PaymentOperationResult,
    ): PaymentOperationResult =
        try {
            action()
        } catch (error: Exception) {
            publishFailure(eventFactory(error))
            throw error
        }

    private fun publishFailure(event: PaymentFailureEvent) {
        failureHandlers.forEach { handler ->
            runCatching { handler.handle(event) }
                .onFailure { handlerError ->
                    log.warn(
                        "Payment failure handler failed. operation={}, provider={}, providerPaymentId={}",
                        event.operation,
                        event.provider,
                        event.providerPaymentId,
                        handlerError,
                    )
                }
        }
    }

}
