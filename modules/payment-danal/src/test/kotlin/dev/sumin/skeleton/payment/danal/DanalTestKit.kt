package dev.sumin.skeleton.payment.danal

import com.sun.net.httpserver.HttpServer
import dev.sumin.skeleton.common.http.DefaultExternalHttpClient
import dev.sumin.skeleton.common.http.DefaultExternalHttpErrorMapper
import dev.sumin.skeleton.common.http.OutboundHttpProperties
import dev.sumin.skeleton.payment.PaymentFailureOutcome
import dev.sumin.skeleton.payment.PaymentFailures
import java.net.InetSocketAddress
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.springframework.web.reactive.function.client.WebClient

internal const val SECRET = "SK_TEST_secretvalue000"
internal const val TX = "202404290001234567890"

internal fun properties(baseUrl: String = "", timeout: Duration = Duration.ofSeconds(5)) = DanalProperties(
    enabled = true,
    secretKey = SECRET,
    clientKey = "CL_TEST_clientvalue000",
    merchantId = "A010084435",
    testMode = true,
    baseUrl = baseUrl,
    confirmTimeout = timeout,
    refundTimeout = timeout,
)

internal fun gateway(baseUrl: String = "", timeout: Duration = Duration.ofSeconds(5)) = DanalPaymentProvider(
    httpClient = DefaultExternalHttpClient(
        webClientBuilder = WebClient.builder(),
        properties = OutboundHttpProperties(defaultConnectTimeout = Duration.ofSeconds(30), defaultResponseTimeout = Duration.ofSeconds(30)),
        defaultErrorMapper = DefaultExternalHttpErrorMapper(),
        customizers = emptyList(),
    ),
    properties = properties(baseUrl, timeout),
)

/** 장부가 이 예외를 어떻게 읽는가 - 결제사 모듈이 아니라 장부의 분류로 본다. */
internal fun outcomeOf(block: () -> Unit): PaymentFailureOutcome {
    try {
        block()
    } catch (e: Exception) {
        return PaymentFailures.outcomeOf(e)
    }
    error("expected the call to fail")
}

/** 루프백에만 묶는 가짜 다날 ONE API. 받은 요청을 남긴다. [delayMillis] 만큼 늦게 답할 수 있다. */
internal class FakeDanal : AutoCloseable {
    data class Req(val path: String, val auth: String?, val body: String)

    val requests: MutableList<Req> = Collections.synchronizedList(mutableListOf())
    private val routes = ConcurrentHashMap<String, Pair<Int, String>>()

    @Volatile
    var delayMillis: Long = 0

    fun on(path: String, status: Int, body: String) {
        routes[path] = status to body
    }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += Req(ex.requestURI.path, ex.requestHeaders.getFirst("Authorization"), ex.requestBody.readBytes().decodeToString())
            if (delayMillis > 0) Thread.sleep(delayMillis)
            val route = routes[ex.requestURI.path] ?: (404 to "")
            val out = route.second.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(route.first, if (out.isEmpty()) -1 else out.size.toLong())
            if (out.isNotEmpty()) ex.responseBody.use { it.write(out) } else ex.close()
        }
        start()
    }
    val baseUrl get() = "http://127.0.0.1:${server.address.port}"
    override fun close() = server.stop(0)
}

internal fun answer(code: String = "SUCCESS", transactionId: String = TX, orderId: String = "ord_1") =
    """{"code":"$code","message":"m","transactionId":"$transactionId","orderId":"$orderId"}"""

/** 취소 응답 - 새 취소 거래 번호와 원거래 번호(`originalTid`). */
internal fun cancelAnswer(cancelId: String, originalTid: String?) =
    """{"code":"SUCCESS","message":"m","transactionId":"$cancelId"${originalTid?.let { ",\"originalTid\":\"$it\"" } ?: ""}}"""
