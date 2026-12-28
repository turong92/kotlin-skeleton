package dev.sumin.skeleton.payment.portone

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard
import dev.sumin.skeleton.payment.PaymentProperties

/**
 * 포트원은 창 마감형이다(결제창이 끝나면 결제도 끝나 있고 서버 승인이 없다). 장부가 그렇게 알지 못하면 마감이 지난 주문을 조회 없이 닫아,
 * 창에서 끝난 결제가 「결제 없음」으로 남고 웹훅이 꺼져 있으면 아무도 다시 열지 않는다. 그래서 켰으면 환경과 무관하게 기동을 막는다.
 * 메시지에는 설정 이름만 싣는다.
 */
internal class PortOneWindowGuard(
    private val portOne: PortOneProperties,
    private val payment: PaymentProperties,
) : DeployGuard {
    override val name = "payment-portone"

    override fun problems(context: DeployContext): List<String> = buildList {
        if (!payment.capturesAtWindow(portOne.providerId)) {
            add("skeleton.payment-portone is on but skeleton.payment.captures-at-window-providers does not list '${portOne.providerId}' - PortOne closes the payment in the checkout window")
        }
        if (!payment.webhook.enabled) {
            add("skeleton.payment-portone is on but skeleton.payment.webhook.enabled=false - a window-closing provider needs its webhook to reopen a late payment")
        }
        // 빈 비밀은 결제사가 서지 않을 뿐이다(비밀 조건). 값이 있는데 키로 풀리지 않으면 모든 웹훅이 조용히 거절된다
        if (portOne.webhookSecret.isNotBlank() && PortOneSignature.keyOf(portOne.webhookSecret) == null) {
            add("skeleton.payment-portone.webhook-secret is not a whsec_ base64 secret - every PortOne webhook would be rejected")
        }
    }
}
