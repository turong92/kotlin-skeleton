package dev.sumin.skeleton.payment.toss

import dev.sumin.skeleton.payment.PaymentMode
import dev.sumin.skeleton.payment.PaymentSettlementLimitException
import dev.sumin.skeleton.payment.SettlementTransaction
import dev.sumin.skeleton.payment.SettlementTransactionKind
import dev.sumin.skeleton.payment.toss.support.FakeTossServer
import dev.sumin.skeleton.payment.toss.support.FakeTossServer.Reply
import dev.sumin.skeleton.payment.toss.support.TossFixtures
import dev.sumin.skeleton.payment.toss.support.realHttpClient
import dev.sumin.skeleton.payment.toss.support.tossProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

/** 정산 조회(`GET /v1/settlements`) — 가짜 토스 서버와 진짜 HTTP 클라이언트로. 마지막 페이지 표시가 없어 빈 배열 · size 미만에서 멈춘다. */
class TossSettlementSourceTest {
    private val server = FakeTossServer()

    @AfterTest
    fun tearDown(): Unit = server.close()

    private fun source(pageSize: Int = 2): TossSettlementSource =
        TossSettlementSource(realHttpClient(), tossProperties(server).copy(settlementPageSize = pageSize))

    private fun pages(vararg pages: List<Map<String, Any?>>) {
        server.on("GET", "/v1/settlements") { request ->
            val page = request.query.orEmpty().split("&").first { it.startsWith("page=") }.substringAfter("=").toInt()
            Reply.Json(200, TossFixtures.json(pages.getOrElse(page - 1) { emptyList() }))
        }
    }

    private fun paid(key: String, amount: Long = 3_000) =
        mapOf("paymentKey" to key, "orderId" to "ord_$key", "currency" to "KRW", "amount" to amount, "approvedAt" to "2026-12-27T10:00:00+09:00", "cancel" to null)

    private fun canceled(key: String) =
        paid(key) + mapOf("cancel" to mapOf("cancelAmount" to 1_000, "canceledAt" to "2026-12-27T11:30:00+09:00", "cancelReason" to TossFixtures.PLANTED.NAME))

    @Test
    fun `reads pages from 1 until a page has fewer rows than size - payments and cancels`(): Unit {
        pages(listOf(paid("pay_a"), canceled("pay_b")), listOf(paid("pay_c", 5_000)))

        val rows = source().transactions(LocalDate.of(2026, 12, 26), LocalDate.of(2026, 12, 28), maxCalls = 5)

        assertEquals(
            listOf(
                SettlementTransaction("pay_a", "ord_pay_a", 3_000, "KRW", SettlementTransactionKind.PAYMENT, Instant.parse("2026-12-27T01:00:00Z")),
                SettlementTransaction("pay_b", "ord_pay_b", 1_000, "KRW", SettlementTransactionKind.CANCEL, Instant.parse("2026-12-27T02:30:00Z")),
                SettlementTransaction("pay_c", "ord_pay_c", 5_000, "KRW", SettlementTransactionKind.PAYMENT, Instant.parse("2026-12-27T01:00:00Z")),
            ),
            rows,
        )
        val requests = server.requests
        assertEquals(listOf("page=1", "page=2"), requests.map { r -> r.query.orEmpty().split("&").first { it.startsWith("page=") } })
        val query = requests.first().query.orEmpty().split("&").toSet()
        assertEquals(setOf("startDate=2026-12-26", "endDate=2026-12-28", "page=1", "size=2"), query)
        assertEquals("Basic " + Base64.getEncoder().encodeToString("${server.secretKey}:".toByteArray()), requests.first().header("authorization"))
    }

    @Test
    fun `a full last page is followed by one call that returns an empty array`(): Unit {
        pages(listOf(paid("pay_a"), paid("pay_b")))

        val rows = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 5)

        assertEquals(listOf("pay_a", "pay_b"), rows.map { it.providerPaymentId })
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `more pages than maxCalls is a limit failure, not a cut list`(): Unit {
        pages(listOf(paid("pay_a"), paid("pay_b")), listOf(paid("pay_c"), paid("pay_d")), listOf(paid("pay_e"), paid("pay_f")))

        assertFailsWith<PaymentSettlementLimitException> {
            source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2)
        }
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `an error answer fails the read`(): Unit {
        server.on("GET", "/v1/settlements", TossFixtures.error(500, "FAILED_INTERNAL_SYSTEM_PROCESSING"))

        assertFails { source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2) }
    }

    @Test
    fun `mode comes from the secret key and dates are cut in Asia Seoul`(): Unit {
        assertEquals(PaymentMode.TEST, source().mode)
        assertEquals(ZoneId.of("Asia/Seoul"), source().zone)
        assertEquals("toss", source().providerId)
    }
}
