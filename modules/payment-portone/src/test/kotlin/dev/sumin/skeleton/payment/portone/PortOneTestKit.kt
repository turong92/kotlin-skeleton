package dev.sumin.skeleton.payment.portone

import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.common.http.DefaultExternalHttpClient
import dev.sumin.skeleton.common.http.DefaultExternalHttpErrorMapper
import dev.sumin.skeleton.common.http.OutboundHttpProperties
import dev.sumin.skeleton.common.time.TimeProvider
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.springframework.web.reactive.function.client.WebClient

/** 시험용 비밀 — Standard Webhooks 모양(`whsec_` + base64)만 흉내 낸다. 진짜 키가 아니다. */
internal val SECRET_BYTES = "portone-test-webhook-secret-bytes".toByteArray()
internal val SECRET = "whsec_" + Base64.getEncoder().encodeToString(SECRET_BYTES)
internal val NOW: Instant = Instant.parse("2026-12-28T10:00:00Z")

internal fun sign(id: String, ts: Long, body: String, key: ByteArray = SECRET_BYTES): String {
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
    return "v1," + Base64.getEncoder().encodeToString(mac.doFinal("$id.$ts.$body".toByteArray()))
}

internal fun properties(baseUrl: String = "") = PortOneProperties(
    enabled = true,
    apiSecret = "test-api-secret",
    webhookSecret = SECRET,
    storeId = "store-test",
    channelKey = "channel-key-test",
    baseUrl = baseUrl,
)

internal fun gateway(baseUrl: String = "", props: PortOneProperties = properties(baseUrl)) = PortOnePaymentProvider(
    httpClient = DefaultExternalHttpClient(
        webClientBuilder = WebClient.builder(),
        properties = OutboundHttpProperties(defaultConnectTimeout = Duration.ofSeconds(30), defaultResponseTimeout = Duration.ofSeconds(30)),
        defaultErrorMapper = DefaultExternalHttpErrorMapper(),
        customizers = emptyList(),
    ),
    properties = props,
    time = TimeProvider { NOW },
)

/** 루프백에만 묶는 가짜 포트원 API. 받은 요청을 남긴다. */
internal class FakePortOne : AutoCloseable {
    data class Req(val method: String, val path: String, val query: String?, val auth: String?, val body: String)

    val requests: MutableList<Req> = Collections.synchronizedList(mutableListOf())
    private val routes = ConcurrentHashMap<String, Pair<Int, String>>()

    fun on(method: String, path: String, status: Int, body: String) {
        routes["$method $path"] = status to body
    }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += Req(ex.requestMethod, ex.requestURI.path, ex.requestURI.query, ex.requestHeaders.getFirst("Authorization"), ex.requestBody.readBytes().decodeToString())
            val route = routes["${ex.requestMethod} ${ex.requestURI.path}"] ?: (404 to """{"type":"PAYMENT_NOT_FOUND","message":"x"}""")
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

internal fun channel(type: String = "LIVE", key: String = "channel-key-test") =
    """{"type":"$type","id":"ch_1","key":"$key","name":"c","pgProvider":"TOSSPAYMENTS","pgMerchantId":"m"}"""

internal fun virtualAccount(expiredAt: String) = """{"type":"PaymentMethodVirtualAccount","accountNumber":"123","expiredAt":"$expiredAt"}"""

internal fun payment(
    status: String,
    id: String = "ord_1",
    total: Long = 10000,
    cancelled: Long = 0,
    cancellations: String = "[]",
    channel: String? = channel(),
    storeId: String = "store-test",
    paidAt: String? = "2026-12-28T09:59:00Z",
    method: String? = null,
) = """
    {"status":"$status","id":"$id","transactionId":"tx_1","storeId":"$storeId","orderName":"주문","currency":"KRW",
     "amount":{"total":$total,"taxFree":0,"discount":0,"paid":${total - cancelled},"cancelled":$cancelled,"cancelledTaxFree":0},
     ${channel?.let { "\"channel\":$it," } ?: ""}${paidAt?.let { "\"paidAt\":\"$it\"," } ?: ""}${method?.let { "\"method\":$it," } ?: ""}"cancellations":$cancellations}
""".trimIndent()

internal fun cancellation(status: String, id: String = "cx_1", amount: Long = 3000) =
    """{"status":"$status","id":"$id","totalAmount":$amount,"taxFreeAmount":0,"vatAmount":0,"reason":"r","requestedAt":"2026-12-28T09:59:30Z","cancelledAt":"2026-12-28T09:59:31Z"}"""

internal fun portOneError(type: String) = """{"type":"$type","message":"x"}"""

internal fun webhookBody(type: String = "Transaction.Paid", paymentId: String = "ord_1") =
    """{"type":"$type","timestamp":"2026-12-28T09:59:59Z","data":{"storeId":"store-test","paymentId":"$paymentId","transactionId":"tx_1"}}"""
