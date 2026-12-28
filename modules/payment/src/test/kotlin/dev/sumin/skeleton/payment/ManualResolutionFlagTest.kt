package dev.sumin.skeleton.payment

import dev.sumin.skeleton.payment.testing.PaymentLedgerKit
import dev.sumin.skeleton.payment.testing.ScriptedGateway.RefundScript
import dev.sumin.skeleton.payment.web.AdminOrderDetailResponse
import dev.sumin.skeleton.payment.web.AdminOrderResponse
import dev.sumin.skeleton.payment.web.AdminRefundResponse
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 운영자 응답의 손 마감 칸 — 화면이 단추를 이 칸으로만 보인다. 판정은 [PaymentManualResolutions] 가 받아 주는 것과 같다:
 * 주문 `manualResolution` 은 조회 없는 결제사이거나 창 마감 결제사의 표시된 `PENDING`(`stuckCapture`), 환불 줄 `manualResolvableAt` 은 정산 작업이 손을 뗀 때.
 */
class ManualResolutionFlagTest {
    private fun queries(kit: PaymentLedgerKit) = PaymentQueries(kit.store, kit.router, kit.writer, kit.properties)

    private fun detail(kit: PaymentLedgerKit, orderId: String) = AdminOrderDetailResponse.of(queries(kit).operatorOrder(orderId))

    @Test
    fun `an order of a provider that can be asked is not resolvable by hand`(): Unit {
        val kit = PaymentLedgerKit()
        val created = kit.createAuthenticated("acc_1", paymentKey = "pay_u")
        kit.orders.confirm("acc_1", created.id, "pay_u", created.amount)

        assertFalse(detail(kit, created.id).order.manualResolution)
        assertFalse(queries(kit).operatorOrders(OperatorOrderQuery()).values.map(AdminOrderResponse::of).single().manualResolution)
    }

    @Test
    fun `an order of a provider without lookup is resolvable by hand, in the list and the detail`(): Unit {
        val (kit, _, order) = paidWithoutLookup()

        assertTrue(detail(kit, order.id).order.manualResolution)
        assertTrue(queries(kit).operatorOrders(OperatorOrderQuery()).values.map(AdminOrderResponse::of).single().manualResolution)
    }

    @Test
    fun `a stuck capturing pending order is resolvable by hand even on a provider that can be asked`(): Unit {
        val kit = PaymentLedgerKit(
            properties = PaymentProperties(webhook = PaymentProperties.Webhook(pathToken = PaymentLedgerKit.WEBHOOK_TOKEN), capturesAtWindowProviders = setOf("scripted")),
        )
        val created = kit.createAuthenticated("acc_1", paymentKey = "pay_s")
        kit.store.inTransaction { tx -> tx.updateOrder(tx.lockOrder(created.id)!!.copy(reviewReason = PaymentReviewReason.CONFIRM_UNRESOLVED)) }
        check(kit.order(created.id).status == PaymentOrderStatus.PENDING)

        assertTrue(detail(kit, created.id).order.manualResolution)
    }

    @Test
    fun `a pending refund line is resolvable by hand only once the settle job has let go of it`(): Unit {
        val setup = paidWithoutLookup()
        setup.inner.scriptRefund(RefundScript.TimeoutApplied)
        val line = setup.kit.refunds.refund("op_1", setup.order.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        val at = detail(setup.kit, setup.order.id).refunds.single().manualResolvableAt!!

        // 정산 대기 시간 전 — 칸의 때가 아직 오지 않았고 서버도 받지 않는다
        assertTrue(at.isAfter(setup.kit.writer.now()))
        assertFailsWith<PaymentRefundNotAllowedException> { setup.kit.manual.resolveRefund("op_1", line.id, succeeded = false, providerRefundId = null, confirmedAtProvider = true) }

        setup.kit.advance(Duration.between(setup.kit.writer.now(), at))
        setup.kit.manual.resolveRefund("op_1", line.id, succeeded = false, providerRefundId = null, confirmedAtProvider = true)
        // 닫힌 줄은 더 손으로 닫을 것이 없다
        assertNull(detail(setup.kit, setup.order.id).refunds.single().manualResolvableAt)
    }

    @Test
    fun `a pending refund line of a provider that can be asked has no hand-closing time`(): Unit {
        val kit = PaymentLedgerKit()
        val created = kit.createAuthenticated("acc_1", paymentKey = "pay_r")
        kit.orders.confirm("acc_1", created.id, "pay_r", created.amount)
        kit.gateway.scriptRefund(RefundScript.TimeoutApplied)
        val line = kit.refunds.refund("op_1", created.id, "OPERATOR", 1000, IdempotencyKey("k-1")).refund
        check(kit.store.findRefund(line.id)!!.status == PaymentRefundStatus.PENDING)

        assertNull(detail(kit, created.id).refunds.single().manualResolvableAt)
        assertNull(AdminRefundResponse.of(line, queries(kit).refundInfo(kit.order(created.id))).manualResolvableAt)
    }
}
