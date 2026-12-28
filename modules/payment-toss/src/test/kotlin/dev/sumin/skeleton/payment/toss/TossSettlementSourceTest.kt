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

    /** 결제 줄 — 수수료 99(fees 두 개: 60 + 39), 지급액 = 금액 − 99, 지급일 12-29. */
    private fun paid(key: String, amount: Long = 3_000) =
        mapOf(
            "paymentKey" to key, "transactionKey" to "tx_$key", "orderId" to "ord_$key", "currency" to "KRW", "amount" to amount, "approvedAt" to "2026-12-27T10:00:00+09:00",
            "fees" to listOf(mapOf("type" to "BASE", "fee" to 60), mapOf("type" to "INSTALLMENT_DISCOUNT", "fee" to 39)), "payOutAmount" to amount - 99, "paidOutDate" to "2026-12-29", "cancel" to null,
        )

    /** 취소 줄 — 거래 키는 취소의 것, 수수료 부호는 결제사가 준 그대로(되돌린 수수료 −33 = 금액 −1,000 − 지급액 −967). */
    private fun canceled(key: String) =
        paid(key) + mapOf(
            "transactionKey" to "tx_cancel_$key", "amount" to -1_000, "fees" to listOf(mapOf("type" to "BASE", "fee" to -33)), "payOutAmount" to -967,
            "cancel" to mapOf("cancelAmount" to 1_000, "canceledAt" to "2026-12-27T11:30:00+09:00", "cancelReason" to TossFixtures.PLANTED.NAME),
        )

    private val payoutDate = LocalDate.of(2026, 12, 29)

    @Test
    fun `reads pages from 1 until a page has fewer rows than size - payments and cancels`(): Unit {
        pages(listOf(paid("pay_a"), canceled("pay_b")), listOf(paid("pay_c", 5_000)))

        val rows = source().transactions(LocalDate.of(2026, 12, 26), LocalDate.of(2026, 12, 28), maxCalls = 5)

        assertEquals(
            listOf(
                SettlementTransaction("pay_a", "ord_pay_a", 3_000, "KRW", SettlementTransactionKind.PAYMENT, Instant.parse("2026-12-27T01:00:00Z"), 99, 2_901, payoutDate, "tx_pay_a"),
                SettlementTransaction("pay_b", "ord_pay_b", 1_000, "KRW", SettlementTransactionKind.CANCEL, Instant.parse("2026-12-27T02:30:00Z"), -33, -967, payoutDate, "tx_cancel_pay_b"),
                SettlementTransaction("pay_c", "ord_pay_c", 5_000, "KRW", SettlementTransactionKind.PAYMENT, Instant.parse("2026-12-27T01:00:00Z"), 99, 4_901, payoutDate, "tx_pay_c"),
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
    fun `a row without payOutAmount fails the read - the fee is never guessed`(): Unit {
        pages(listOf(paid("pay_a") - "payOutAmount"))
        assertFailsWith<IllegalStateException> { source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2) }
    }

    @Test
    fun `the fee is amount minus payOutAmount - the documented rule, not the fees sum`(): Unit {
        // fees[] 없이도 문서의 식(payOutAmount = amount − fee)으로 수수료가 나온다
        pages(listOf(paid("pay_a") - "fees"))

        val row = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2).single()

        assertEquals(99L, row.fee)
        assertEquals(2_901L, row.payout)
    }

    @Test
    fun `fees that disagree with amount minus payOutAmount leave the fee unknown`(): Unit {
        // 무이자 할부(카드사 부담 INSTALLMENT_DISCOUNT)가 합에 들어 합이 실제로 빠진 돈보다 크다 — 어느 쪽도 고르지 않고 「모름」
        pages(listOf(paid("pay_a") + mapOf("fees" to listOf(mapOf("type" to "BASE", "fee" to 99), mapOf("type" to "INSTALLMENT_DISCOUNT", "fee" to 150)))))

        val row = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2).single()

        assertEquals(null, row.fee)
        assertEquals(2_901L, row.payout)
    }

    @Test
    fun `a cancel row whose top-level amount is not the cancel amount leaves the fee unknown`(): Unit {
        // 최상위 amount 가 원래 결제 금액(3,000)이면 amount − payOutAmount 는 수수료가 아니다
        pages(listOf(canceled("pay_a") + mapOf("amount" to 3_000, "fees" to null)))

        val row = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2).single()

        assertEquals(1_000L, row.amount)
        assertEquals(null, row.fee)
    }

    @Test
    fun `a cancel row whose amount and payOutAmount have different signs leaves the fee unknown`(): Unit {
        pages(listOf(canceled("pay_a") + mapOf("payOutAmount" to 967, "fees" to null)))

        val row = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2).single()

        assertEquals(null, row.fee)
    }

    @Test
    fun `a cancel row whose amount and payOutAmount are both positive leaves the fee unknown`(): Unit {
        // 크기만 온 취소 줄(1,000 · 967)을 그대로 빼면 +33 「더 낸 수수료」가 된다 — 취소 줄은 음수 amount 일 때만 믿는다
        pages(listOf(canceled("pay_a") + mapOf("amount" to 1_000, "payOutAmount" to 967, "fees" to null)))

        val row = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2).single()

        assertEquals(1_000L, row.amount)
        assertEquals(null, row.fee)
    }

    @Test
    fun `a cancel row is keyed by the cancel's own transaction key first`(): Unit {
        pages(listOf(canceled("pay_a") + mapOf("cancel" to mapOf("cancelAmount" to 1_000, "canceledAt" to "2026-12-27T11:30:00+09:00", "transactionKey" to "tx_inner"))))

        val row = source().transactions(LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 27), maxCalls = 2).single()

        assertEquals("tx_inner", row.transactionKey)
        assertEquals(-33L, row.fee)
    }

    @Test
    fun `toss reports fees`(): Unit {
        assertEquals(true, source().reportsFees)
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
