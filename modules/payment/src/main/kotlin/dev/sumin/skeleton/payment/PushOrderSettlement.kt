package dev.sumin.skeleton.payment

import org.slf4j.Logger

/**
 * 푸시형 결제사([PaymentPushGateway], 서버 승인 없이 웹훅이 사실)의 열린 `PENDING` 을 닫기 전에 거래 번호로 묻는 길 — 같은 품목의 새 주문([PaymentOrders])과
 * 만료 작업([OrderExpireTaskHandler])이 같이 쓴다. 묻기는 락 · 트랜잭션 밖([askPushProvider]), 맞추기는 락 안([PaymentConvergence.settlePushOrder]).
 */
internal class PushAnswer(val providerPaymentId: String, val mode: PaymentMode, val snapshot: PaymentSnapshot?)

internal fun PaymentProviderRouter.isPushProvider(providerId: String): Boolean = gateways(PaymentPushGateway::class).any { it.providerId == providerId }

/**
 * 거래 번호로 묻는다. 거래가 없거나 · 조회 능력이 없거나 · 모드가 다르거나 · 실패하면 null(모름 - 닫지 않는다). **결제 마감이 지난 줄에만 부른다.**
 * 답이 「아직 결제가 시작되지 않은 열린 거래」([PaymentSnapshot.cancellable])면 그 거래를 결제사 쪽에서 취소하고([PaymentTransactionCancelGateway]) 만료로 답한다 -
 * 버린 결제창의 거래는 결제사가 스스로 닫지 않아 그대로 두면 주문이 영영 `PENDING` 이다. 취소 능력이 없거나 취소가 실패하면(그 사이 결제됨 등) 진행 중 그대로 - 다음 조회가 맞춘다.
 */
internal fun askPushProvider(router: PaymentProviderRouter, order: PaymentOrder, log: Logger): PushAnswer? =
    lookupPush(router, order, log)?.let { answer ->
        val snapshot = answer.snapshot
        if (snapshot == null || snapshot.status != ProviderPaymentStatus.IN_PROGRESS || !snapshot.cancellable) answer
        else PushAnswer(answer.providerPaymentId, answer.mode, cancelOpenTransaction(router, order, snapshot, log))
    }

/** 취소했으면 만료 답, 못 했으면 받은 답 그대로(진행 중). */
private fun cancelOpenTransaction(router: PaymentProviderRouter, order: PaymentOrder, snapshot: PaymentSnapshot, log: Logger): PaymentSnapshot {
    val canceller = try {
        router.gateway(order.provider, PaymentTransactionCancelGateway::class)
    } catch (e: PaymentCapabilityUnsupportedException) {
        log.warn("an expired push order has an open transaction the provider cannot cancel order={}", order.id)
        return snapshot
    }
    return try {
        canceller.cancelTransaction(snapshot.providerPaymentId)
        snapshot.copy(status = ProviderPaymentStatus.EXPIRED, cancellable = false)
    } catch (e: Exception) {
        log.warn("canceling the open transaction of an expired push order failed order={} exception={}", order.id, e.javaClass.simpleName)
        snapshot
    }
}

private fun lookupPush(router: PaymentProviderRouter, order: PaymentOrder, log: Logger): PushAnswer? {
    val txn = order.providerPaymentId ?: return null
    val gateway = try {
        router.gateway(order.provider, PaymentLookupGateway::class)
    } catch (e: PaymentProviderNotFoundException) {
        return null
    } catch (e: PaymentCapabilityUnsupportedException) {
        return null
    }
    if (gateway.mode != order.providerMode) return null
    return try {
        PushAnswer(txn, gateway.mode, gateway.lookup(PaymentLookupQuery(providerPaymentId = txn, orderId = order.id, recurring = false)))
    } catch (e: Exception) {
        log.warn("payment lookup failed for an open push order order={} exception={}", order.id, e.javaClass.simpleName)
        null
    }
}
