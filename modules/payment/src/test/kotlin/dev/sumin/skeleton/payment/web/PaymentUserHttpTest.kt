package dev.sumin.skeleton.payment.web

import dev.sumin.skeleton.payment.PaymentAmount
import dev.sumin.skeleton.payment.PaymentOrderStatus
import dev.sumin.skeleton.payment.testing.InMemoryPaymentLedgerStore
import dev.sumin.skeleton.payment.testing.ScriptedGateway
import dev.sumin.skeleton.payment.web.PaymentHttpSupport.asUser
import dev.sumin.skeleton.payment.web.PaymentHttpSupport.keys
import dev.sumin.skeleton.payment.web.PaymentHttpSupport.read
import dev.sumin.skeleton.paymenttest.InMemoryLedgerBeans
import dev.sumin.skeleton.paymenttest.PaymentWebTestApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * 사용자 경로(스펙 §7 · 계약 문서): 경로 · 상태 코드 · 오류 코드, 남의 것 = 없는 것, 사용자 응답에 운영자 칸이 없다.
 * 진짜 자동설정 순서로 조립한 메모리 장부 위에서 돈다 — 컨트롤러가 서비스를 **바깥 트랜잭션 없이** 부르는지는 서비스 입구의 검사가 증명한다.
 */
@SpringBootTest(
    classes = [PaymentWebTestApplication::class],
    // 한 컨텍스트에서 주문을 수십 번 만든다 — 한도 시험은 PaymentOrderRateLimitHttpTest 가 따로 한다
    properties = [
        "skeleton.payment.http.order-rate-limit.account-capacity=100000",
        "skeleton.payment.http.order-rate-limit.ip-capacity=100000",
        "skeleton.web.client-ip.mode=cloudflare",
        "skeleton.web.client-ip.trusted-proxies=127.0.0.1/32",
        "skeleton.payment.subscription.cancel.policies.KR=korea",
        "skeleton.payment.routing.country-providers.KR=toss",
    ],
)
@AutoConfigureMockMvc
@Import(InMemoryLedgerBeans::class)
class PaymentUserHttpTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var store: InMemoryPaymentLedgerStore
    @Autowired lateinit var gateway: ScriptedGateway

    private val base = "/api/v1/payments"
    private var sequence = 0

    private fun account() = "acc_http_${System.nanoTime()}_${sequence++}"

    private fun createOrder(account: String, key: String = "k-${System.nanoTime()}", itemRef: String = "cheer-3000", quantity: Int? = null): ResultActions =
        mvc.perform(
            post("$base/orders").asUser(account).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("""{"itemType":"cheer","itemRef":"$itemRef"${quantity?.let { ""","quantity":$it""" } ?: ""}}"""),
        )

    private fun newOrder(account: String): String =
        read(createOrder(account).andExpect(status().isCreated).andReturn().response.contentAsString)["value"]["order"]["id"].asString()

    private fun confirm(account: String, orderId: String, paymentKey: String, amount: String = "3000"): ResultActions =
        mvc.perform(post("$base/orders/$orderId/confirm").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"providerPaymentId":"$paymentKey","amount":$amount}"""))

    private fun paidOrder(account: String): String {
        val id = newOrder(account)
        val key = "pay_$id"
        gateway.authenticate(key, id, PaymentAmount(3000, "KRW"))
        confirm(account, id, key).andExpect(status().isOk).andExpect(jsonPath("$.value.status").value("PAID"))
        return id
    }

    private fun refundRequest(account: String, orderId: String, key: String = "r-${System.nanoTime()}", body: String = """{"reasonCode":"CUSTOMER_REQUEST"}"""): ResultActions =
        mvc.perform(post("$base/orders/$orderId/refund-requests").asUser(account).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `creating an order is 201 and the same key again is 200 with the same order - no key 400, same key with another body 409, a refused item 422`() {
        val account = account()
        val first = createOrder(account, "same-key").andExpect(status().isCreated)
            .andExpect(jsonPath("$.value.order.status").value("PENDING"))
            .andExpect(jsonPath("$.value.order.amount.amount").value(3000))
            .andExpect(jsonPath("$.value.checkout.kind").value("SCRIPTED_WINDOW"))
            .andReturn().response.contentAsString

        val again = createOrder(account, "same-key").andExpect(status().isOk).andReturn().response.contentAsString

        assertEquals(read(first)["value"]["order"]["id"], read(again)["value"]["order"]["id"])

        mvc.perform(post("$base/orders").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"itemType":"cheer","itemRef":"cheer-3000"}""")).andExpect(status().isBadRequest)
        createOrder(account, "same-key", itemRef = "cheer-5000").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PAYMENT.IDEMPOTENCY_CONFLICT"))
        createOrder(account, itemRef = "cheer-999999").andExpect(status().`is`(422)).andExpect(jsonPath("$.code").value("PAYMENT.ITEM_NOT_PURCHASABLE"))
    }

    @Test
    fun `config says whether payments can be taken, and when it says not available creating an order is 503 UNAVAILABLE and makes no order`() {
        val account = account()
        mvc.perform(get("$base/config").asUser(account)).andExpect(jsonPath("$.value.available").value(true)).andExpect(jsonPath("$.value.testMode").value(true))
            .andExpect(jsonPath("$.value.testModes.scripted").value(true)) // 결제사마다 - 화면이 고른 결제사의 시험 표시를 그린다
        val orders = store.allOrders().size
        gateway.checkoutReady = false
        try {
            mvc.perform(get("$base/config").asUser(account)).andExpect(jsonPath("$.value.available").value(false))
            createOrder(account, "k-unavail").andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("PAYMENT.UNAVAILABLE"))
        } finally {
            gateway.checkoutReady = true
        }
        assertEquals(orders, store.allOrders().size)
    }

    @Test
    fun `config lists the easy pays of a provider so the screen can draw its buttons before any order exists - and has no entry when the list is empty`() {
        val account = account()
        mvc.perform(get("$base/config").asUser(account)).andExpect(jsonPath("$.value.easyPays").isEmpty)
        gateway.easyPays = listOf("NAVERPAY", "KAKAOPAY")
        try {
            mvc.perform(get("$base/config").asUser(account)).andExpect(jsonPath("$.value.easyPays.scripted[0]").value("NAVERPAY")).andExpect(jsonPath("$.value.easyPays.scripted[1]").value("KAKAOPAY"))
        } finally {
            gateway.easyPays = emptyList()
        }
    }

    @Test
    fun `config tells the country the server decided, its provider and the cancel policy of that country - and not available when the country's own provider cannot open`() {
        val account = account()
        mvc.perform(get("$base/config").asUser(account).header("CF-IPCountry", "US")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.country").value("US")).andExpect(jsonPath("$.value.provider").value("scripted"))
            .andExpect(jsonPath("$.value.cancelPolicy.key").value("period-end-only")).andExpect(jsonPath("$.value.available").value(true))
        // KR is mapped to a provider that is not here: no other provider is offered, the cancel policy still follows the country
        mvc.perform(get("$base/config").asUser(account).header("CF-IPCountry", "KR")).andExpect(jsonPath("$.value.country").value("KR"))
            .andExpect(jsonPath("$.value.provider").value(null as Any?)).andExpect(jsonPath("$.value.available").value(false))
            .andExpect(jsonPath("$.value.cancelPolicy.key").value("korea")).andExpect(jsonPath("$.value.cancelPolicy.withdrawalDays").value(7))
    }

    private fun createFrom(account: String, country: String, key: String, body: String = """{"itemType":"cheer","itemRef":"cheer-3000"}"""): ResultActions =
        mvc.perform(post("$base/orders").asUser(account).header("CF-IPCountry", country).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `an order records the server's country, a body provider or country changes nothing, and a Korean visitor whose provider is closed gets 503 and no order`() {
        val account = account()
        val before = store.allOrders().size
        createFrom(account, "KR", "k-closed-${System.nanoTime()}").andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("PAYMENT.UNAVAILABLE"))
        assertEquals(before, store.allOrders().size)

        val id = read(
            createFrom(account, "US", "k-ctry-${System.nanoTime()}", """{"itemType":"cheer","itemRef":"cheer-3000","provider":"paddle","country":"KR"}""")
                .andExpect(status().isCreated).andReturn().response.contentAsString,
        )["value"]["order"]["id"].asString()
        val order = store.allOrders().single { it.id == id }
        assertEquals("US", order.country)
        assertEquals("scripted", order.provider)
    }

    @Test
    fun `the same key sent again after the visitor's country changed gives the same order as it was made - even from a country whose provider is closed`() {
        val account = account()
        val key = "k-flip-${System.nanoTime()}"
        val first = read(createFrom(account, "US", key).andExpect(status().isCreated).andReturn().response.contentAsString)["value"]["order"]["id"].asString()
        val again = read(createFrom(account, "KR", key).andExpect(status().isOk).andReturn().response.contentAsString)["value"]["order"]["id"].asString()
        assertEquals(first, again)
    }

    @Test
    fun `confirm hands the approval token of a redirect checkout to the provider - and a token that is not a short string is a 400 before the provider`() {
        val account = account()
        val id = newOrder(account)
        gateway.authenticate("pay_$id", id, PaymentAmount(3000, "KRW"))
        val calls = gateway.confirmRequests.size
        mvc.perform(post("$base/orders/$id/confirm").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"providerPaymentId":"pay_$id","amount":3000,"approvalToken":123}"""))
            .andExpect(status().isBadRequest)
        assertEquals(calls, gateway.confirmRequests.size)

        mvc.perform(post("$base/orders/$id/confirm").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"providerPaymentId":"pay_$id","amount":3000,"approvalToken":"pg_tok"}"""))
            .andExpect(status().isOk)
        assertEquals("pg_tok", gateway.confirmRequests.last().approvalToken)
    }

    @Test
    fun `an order whose provider fixed the transaction id at checkout is confirmed without the buyer knowing it - the stored id is used, and another id is refused`() {
        val account = account()
        gateway.checkoutPaymentId = { order -> "TID_${order.orderId}" }
        try {
            val id = newOrder(account)
            gateway.authenticate("TID_$id", id, PaymentAmount(3000, "KRW"))
            val calls = gateway.confirmRequests.size

            mvc.perform(post("$base/orders/$id/confirm").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"providerPaymentId":"TID_other","amount":3000,"approvalToken":"tok"}"""))
                .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PAYMENT.ORDER_NOT_PAYABLE"))
            assertEquals(calls, gateway.confirmRequests.size)

            mvc.perform(post("$base/orders/$id/confirm").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"amount":3000,"approvalToken":"tok"}"""))
                .andExpect(status().isOk).andExpect(jsonPath("$.value.status").value("PAID"))
            assertEquals("TID_$id", gateway.confirmRequests.last().providerPaymentId)
        } finally {
            gateway.checkoutPaymentId = null
        }
    }

    @Test
    fun `a confirm without a payment id for an order that has none stored is a 400 before the provider`() {
        val account = account()
        val id = newOrder(account)
        val calls = gateway.confirmRequests.size

        mvc.perform(post("$base/orders/$id/confirm").asUser(account).contentType(MediaType.APPLICATION_JSON).content("""{"amount":3000}"""))
            .andExpect(status().isBadRequest)

        assertEquals(calls, gateway.confirmRequests.size)
    }

    @Test
    fun `confirm maps the outcomes - paid 200 with the card, unknown answer 202 CONFIRMING, changed amount 400 before the provider, refused card 402 with a category`() {
        val account = account()
        val paid = newOrder(account)
        gateway.authenticate("pay_$paid", paid, PaymentAmount(3000, "KRW"))
        confirm(account, paid, "pay_$paid").andExpect(status().isOk)
            .andExpect(jsonPath("$.value.status").value("PAID"))
            .andExpect(jsonPath("$.value.card.issuer").value("HYUNDAI"))
            .andExpect(jsonPath("$.value.card.last4").value("1234"))

        val unknown = newOrder(account)
        gateway.authenticate("pay_$unknown", unknown, PaymentAmount(3000, "KRW"))
        gateway.script(ScriptedGateway.ConfirmScript.TimeoutNotApplied)
        confirm(account, unknown, "pay_$unknown").andExpect(status().isAccepted).andExpect(jsonPath("$.value.status").value("CONFIRMING"))

        // 같은 품목의 열린 주문은 하나(open-order-guard) - 확인 중 · 열린 주문 뒤의 경우는 다른 계정으로
        val changedAccount = account()
        val changed = newOrder(changedAccount)
        gateway.authenticate("pay_$changed", changed, PaymentAmount(3000, "KRW"))
        val calls = gateway.confirmCalls.size
        confirm(changedAccount, changed, "pay_$changed", amount = "2999").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("PAYMENT.AMOUNT_MISMATCH"))
        assertEquals(calls, gateway.confirmCalls.size)
        confirm(changedAccount, changed, "pay_x", amount = "\"3000\"").andExpect(status().isBadRequest)
        confirm(changedAccount, changed, "", amount = "3000").andExpect(status().isBadRequest)

        val declinedAccount = account()
        val declined = newOrder(declinedAccount)
        gateway.authenticate("pay_$declined", declined, PaymentAmount(3000, "KRW"))
        gateway.script(ScriptedGateway.ConfirmScript.Decline("REJECT_CARD_COMPANY"))
        confirm(declinedAccount, declined, "pay_$declined").andExpect(status().isPaymentRequired)
            .andExpect(jsonPath("$.code").value("PAYMENT.DECLINED"))
            .andExpect(jsonPath("$.data.providerCode").value("REJECT_CARD_COMPANY"))
            .andExpect(jsonPath("$.data.category").value("CARD_DECLINED"))
    }

    @Test
    fun `a new key for an item whose payment is being confirmed is 409 ORDER_CONFIRMING with that order in data - no second order`() {
        val account = account()
        val confirming = newOrder(account)
        gateway.authenticate("pay_$confirming", confirming, PaymentAmount(3000, "KRW"))
        gateway.script(ScriptedGateway.ConfirmScript.TimeoutNotApplied)
        confirm(account, confirming, "pay_$confirming").andExpect(status().isAccepted)

        createOrder(account, key = "again-${System.nanoTime()}").andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("PAYMENT.ORDER_CONFIRMING"))
            .andExpect(jsonPath("$.data.orderId").value(confirming))
        assertEquals(1, store.allOrders().count { it.accountId == account })
    }

    @Test
    fun `someone else's order and a missing order are the same 404 on every path`() {
        val owner = account()
        val other = account()
        val id = newOrder(owner)
        val body = """{"providerPaymentId":"pay_x","amount":3000}"""
        val missing = "ord_${"0".repeat(32)}"

        listOf(id, missing).forEach { target ->
            mvc.perform(get("$base/orders/$target").asUser(other)).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("PAYMENT.ORDER_NOT_FOUND"))
            mvc.perform(post("$base/orders/$target/confirm").asUser(other).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("PAYMENT.ORDER_NOT_FOUND"))
            mvc.perform(post("$base/orders/$target/abandon").asUser(other)).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("PAYMENT.ORDER_NOT_FOUND"))
            refundRequest(other, target).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("PAYMENT.ORDER_NOT_FOUND"))
        }
        assertEquals(PaymentOrderStatus.PENDING, store.findOrder(id)!!.status, "the other caller changed nothing")
    }

    @Test
    fun `a cursor whose time or id is outside what the databases hold, or that is not ours, is 400 - not a 500 from the query`() {
        fun cursor(text: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
        listOf("o.-1.ord_x", "o.9223372036854775807.ord_x", "o.1700000000000000.ord\u0000x").forEach { raw ->
            mvc.perform(get("$base/orders?cursor=${cursor(raw)}").asUser(account())).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        }
        mvc.perform(get("$base/orders?cursor=not-a-cursor").asUser(account())).andExpect(status().isBadRequest)
    }

    @Test
    fun `a refund request is 201 and only a request, the same key is 200 with the same line, and the input and state errors are 400 and 409`() {
        val account = account()
        val paid = paidOrder(account)

        refundRequest(account, paid, body = """{"reasonCode":"OPERATOR"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("COMMON.VALIDATION_FAILED"))
        refundRequest(account, paid, body = """{"reasonCode":"CUSTOMER_REQUEST","amount":3001}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("PAYMENT.REFUND_AMOUNT_EXCEEDED"))
        val first = refundRequest(account, paid, "r-same", """{"reasonCode":"DUPLICATE","amount":1000}""").andExpect(status().isCreated)
            .andExpect(jsonPath("$.value.status").value("REQUESTED")).andExpect(jsonPath("$.value.origin").value("USER"))
            .andReturn().response.contentAsString
        val again = refundRequest(account, paid, "r-same", """{"reasonCode":"DUPLICATE","amount":1000}""").andExpect(status().isOk).andReturn().response.contentAsString

        assertEquals(read(first)["value"]["id"], read(again)["value"]["id"])
        assertEquals(emptyList(), gateway.refundCalls.filter { it.providerPaymentId == "pay_$paid" }, "asking is not refunding")
        refundRequest(account, paid).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PAYMENT.REFUND_IN_PROGRESS"))
        refundRequest(account, newOrder(account)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PAYMENT.REFUND_NOT_ALLOWED"))
    }

    @Test
    fun `withdrawing my own request gives the line back as withdrawn by me, a second time is 409, and someone else's line is 404`() {
        val account = account()
        val paid = paidOrder(account)
        val line = read(refundRequest(account, paid).andReturn().response.contentAsString)["value"]["id"].asString()

        mvc.perform(post("$base/refunds/$line/withdraw").asUser(account())).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("PAYMENT.REFUND_NOT_FOUND"))
        mvc.perform(post("$base/refunds/rfd_${"0".repeat(32)}/withdraw").asUser(account)).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("PAYMENT.REFUND_NOT_FOUND"))
        mvc.perform(post("$base/refunds/$line/withdraw").asUser(account)).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.status").value("WITHDRAWN"))
            .andExpect(jsonPath("$.value.closedBy").value("USER"))
        mvc.perform(post("$base/refunds/$line/withdraw").asUser(account)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PAYMENT.REFUND_NOT_ALLOWED"))
    }

    @Test
    fun `no user response carries a provider payment number, a review reason, an operator id, a failure code, an internal key or an inbox field`() {
        val account = account()
        val paid = paidOrder(account)
        store.inTransaction { tx ->
            val locked = tx.lockOrder(paid)!!
            tx.updateOrder(locked.copy(reviewReason = dev.sumin.skeleton.payment.PaymentReviewReason.AMOUNT_MISMATCH, failureCode = null))
        }
        val line = read(refundRequest(account, paid).andReturn().response.contentAsString)["value"]["id"].asString()
        val bodies = listOf(
            mvc.perform(get("$base/orders/$paid").asUser(account)).andReturn().response.contentAsString,
            mvc.perform(get("$base/orders").asUser(account)).andReturn().response.contentAsString,
            mvc.perform(post("$base/refunds/$line/withdraw").asUser(account)).andReturn().response.contentAsString,
            confirm(account, paid, "pay_$paid").andReturn().response.contentAsString,
        ).map(::read)

        val forbidden = setOf(
            "providerPaymentId", "provider", "providerMode", "reviewReason", "requestedBy", "decidedBy", "providerRefundId", "expectedRemaining",
            "dedupeKey", "openKey", "payload", "payloadHash", "eventKey", "accountId", "accountErasedAt", "taxAmount", "paidAmount", "events", "confirmStartedAt",
        )
        bodies.forEach { body -> assertEquals(emptySet(), keys(body) intersect forbidden, "user body leaks: $body") }
        bodies.forEach { body -> assertTrue("pay_$paid" !in body.toString(), "the provider payment number is not in a user response") }
    }

}
