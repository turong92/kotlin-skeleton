package dev.sumin.skeleton.payment

import org.slf4j.Logger

/**
 * 푸시형 결제사([PaymentPushGateway], 서버 승인 없이 웹훅이 사실)의 열린 `PENDING` 을 닫기 전에 거래 번호로 묻는 길 — 같은 품목의 새 주문([PaymentOrders])과
 * 만료 작업([OrderExpireTaskHandler])이 같이 쓴다. 묻기는 락 · 트랜잭션 밖([askPushProvider]), 맞추기는 락 안([PaymentConvergence.settlePushOrder]).
 */
internal class PushAnswer(val providerPaymentId: String, val mode: PaymentMode, val snapshot: PaymentSnapshot?)

internal fun PaymentProviderRouter.isPushProvider(providerId: String): Boolean = gateways(PaymentPushGateway::class).any { it.providerId == providerId }

/** 거래 번호로 묻는다. 거래가 없거나 · 조회 능력이 없거나 · 모드가 다르거나 · 실패하면 null(모름 - 닫지 않는다). */
internal fun askPushProvider(router: PaymentProviderRouter, order: PaymentOrder, log: Logger): PushAnswer? {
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
