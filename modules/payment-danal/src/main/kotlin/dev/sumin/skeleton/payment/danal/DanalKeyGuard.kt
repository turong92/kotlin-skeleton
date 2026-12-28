package dev.sumin.skeleton.payment.danal

import dev.sumin.skeleton.common.deploy.DeployContext
import dev.sumin.skeleton.common.deploy.DeployGuard

/**
 * 다날 키가 제 칸에 들어 있는지 본다. 값은 메시지에 싣지 않는다 - 칸 이름과 접두어만.
 * - 비밀 키(`secret-key`)는 `SK_` 로 시작해야 한다. 결제창용 클라이언트 키(`CL_`)를 넣으면 승인 · 취소가 모두 401 로 모름이 된다 - 기동 실패.
 * - 클라이언트 키(`client-key`)는 결제창으로 브라우저에 나간다. 거기 비밀 키가 있으면 비밀이 새므로 기동 실패.
 * - 시험 모드가 아닌데 시험 비밀 키(`SK_TEST_`)면 경고만 한다(실제 돈이 움직이지 않는다).
 */
internal class DanalKeyGuard(private val properties: DanalProperties) : DeployGuard {
    override val name: String = "payment-danal"

    override fun problems(context: DeployContext): List<String> = buildList {
        val secret = properties.secretKey.trim()
        if (secret.isNotEmpty() && !secret.startsWith(SECRET_PREFIX)) {
            val hint = if (secret.startsWith(CLIENT_PREFIX)) " - a $CLIENT_PREFIX key is the public client key" else ""
            add("$PREFIX.secret-key must be a Danal secret key starting with $SECRET_PREFIX$hint")
        }
        if (properties.clientKey.trim().startsWith(SECRET_PREFIX)) {
            add("$PREFIX.client-key holds a $SECRET_PREFIX secret key - it is sent to the browser; put the $CLIENT_PREFIX client key there")
        }
    }

    override fun warnings(context: DeployContext): List<String> =
        if (!properties.testMode && properties.secretKey.trim().startsWith(TEST_SECRET_PREFIX)) {
            listOf("$PREFIX.secret-key is a test key ($TEST_SECRET_PREFIX) while $PREFIX.test-mode=false - no real money moves")
        } else {
            emptyList()
        }

    private companion object {
        const val PREFIX = "skeleton.payment-danal"
        const val SECRET_PREFIX = "SK_"
        const val TEST_SECRET_PREFIX = "SK_TEST_"
        const val CLIENT_PREFIX = "CL_"
    }
}
