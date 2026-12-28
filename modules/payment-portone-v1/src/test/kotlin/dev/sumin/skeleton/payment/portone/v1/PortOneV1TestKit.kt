package dev.sumin.skeleton.payment.portone.v1

import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.common.http.DefaultExternalHttpClient
import dev.sumin.skeleton.common.http.DefaultExternalHttpErrorMapper
import dev.sumin.skeleton.common.http.OutboundHttpProperties
import dev.sumin.skeleton.common.time.TimeProvider
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.springframework.web.reactive.function.client.WebClient

internal val NOW: Instant = Instant.parse("2026-12-28T10:00:00Z")

/** 시험이 앞으로 돌릴 수 있는 시계. */
internal class Clock(var now: Instant = NOW) : TimeProvider {
    override fun now(): Instant = now
}

internal fun properties(baseUrl: String = "", testMode: Boolean = false) = PortOneV1Properties(
    enabled = true,
    impKey = "test-imp-key",
    impSecret = "test-imp-secret",
    impCode = "imp00000000",
    channelKey = "channel-key-test",
    baseUrl = baseUrl,
    testMode = testMode,
)

internal fun gateway(baseUrl: String = "", clock: TimeProvider = Clock(), testMode: Boolean = false) = PortOneV1PaymentProvider(
    httpClient = DefaultExternalHttpClient(
        webClientBuilder = WebClient.builder(),
        properties = OutboundHttpProperties(defaultConnectTimeout = Duration.ofSeconds(30), defaultResponseTimeout = Duration.ofSeconds(30)),
        defaultErrorMapper = DefaultExternalHttpErrorMapper(),
        customizers = emptyList(),
    ),
    properties = properties(baseUrl, testMode),
    time = clock,
)

/** 루프백에만 묶는 가짜 아임포트 API. 받은 요청을 남긴다. 한 경로에 답을 여럿 걸면 차례로 주고 마지막 답을 되풀이한다. 토큰 발급은 기본으로 걸려 있다. */
internal class FakeIamport : AutoCloseable {
    data class Req(val method: String, val path: String, val query: String?, val auth: String?, val contentType: String?, val body: String)

    val requests: MutableList<Req> = Collections.synchronizedList(mutableListOf())
    private val routes = ConcurrentHashMap<String, MutableList<Pair<Int, String>>>()

    init {
        on("POST", "/users/getToken", 200, token("tok_1"))
    }

    fun on(method: String, path: String, status: Int, vararg bodies: String) {
        routes["$method $path"] = bodies.map { status to it }.toMutableList()
    }

    fun calls(path: String) = requests.filter { it.path == path }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += Req(
                ex.requestMethod, ex.requestURI.path, ex.requestURI.query, ex.requestHeaders.getFirst("Authorization"),
                ex.requestHeaders.getFirst("Content-Type"), ex.requestBody.readBytes().decodeToString(),
            )
            val queue = routes["${ex.requestMethod} ${ex.requestURI.path}"]
            val route = when {
                queue == null -> 404 to """{"code":1,"message":"x","response":null}"""
                queue.size > 1 -> queue.removeAt(0)
                else -> queue.single()
            }
            val out = route.second.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(route.first, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        start()
    }
    val baseUrl get() = "http://127.0.0.1:${server.address.port}"
    override fun close() = server.stop(0)
}

/** 서버 시각 `now` 와 만료 `expired_at` 은 유닉스 초 - 30분짜리. */
internal fun token(value: String, now: Instant = NOW, life: Long = 1800) =
    """{"code":0,"message":null,"response":{"access_token":"$value","now":${now.epochSecond},"expired_at":${now.epochSecond + life}}}"""

internal fun ok(response: String) = """{"code":0,"message":null,"response":$response}"""

internal fun failure(code: Int = -1) = """{"code":$code,"message":"이미 전액취소된 주문입니다.","response":null}"""

internal fun payment(
    status: String,
    impUid: String = "imp_100",
    merchantUid: String = "ord_1",
    amount: Long = 10000,
    cancelAmount: Long = 0,
    payMethod: String = "card",
    vbankNum: String? = null,
    cancelHistory: String = "[]",
    paidAt: Long = if (status == "paid" || status == "cancelled") NOW.epochSecond - 60 else 0,
    vbankDate: Long = if (vbankNum != null) NOW.epochSecond + 86400 else 0,
    sandbox: Boolean = false,
    amountJson: String = amount.toString(),
) = """
    {"imp_uid":"$impUid","merchant_uid":"$merchantUid","pay_method":"$payMethod","pg_tid":"pg_1","amount":$amountJson,"cancel_amount":$cancelAmount,"currency":"KRW","sandbox":$sandbox,
     "status":"$status","started_at":${NOW.epochSecond - 120},"paid_at":$paidAt,"failed_at":0,"cancelled_at":0,
     "vbank_num":${vbankNum?.let { "\"$it\"" } ?: "null"},"vbank_date":$vbankDate,"vbank_issued_at":${if (vbankNum != null) NOW.epochSecond - 60 else 0},
     "cancel_history":$cancelHistory}
""".trimIndent()

/** `GET /payments/findAll/{merchant_uid}` 의 한 쪽 - 기본 정렬은 최근 시작한 시도부터. */
internal fun attempts(vararg payments: String, next: Int = 0) =
    ok("""{"total":${payments.size},"previous":0,"next":$next,"list":[${payments.joinToString(",")}]}""")

internal fun cancelEntry(id: String = "cx_1", amount: Long = 3000, at: Long = NOW.epochSecond - 30) =
    """{"pg_tid":"pg_c1","amount":$amount,"cancelled_at":$at,"reason":"r","cancellation_id":"$id"}"""

internal fun webhookBody(impUid: String = "imp_100", merchantUid: String = "ord_1", status: String = "paid") =
    """{"imp_uid":"$impUid","merchant_uid":"$merchantUid","status":"$status"}"""
