package dev.sumin.skeleton.adminrelay

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.SimpleErrorCode
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorAction
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.authz.OperatorRef
import dev.sumin.skeleton.common.authz.OperatorResult
import jakarta.servlet.http.HttpServletRequest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication

/**
 * 어드민 서버가 앱 api 를 서비스 자격으로 대신 부른다(받는 쪽: `admin-service-caller`). 앱의 컨트롤러는 [RelayRoute] 를 만들고 [handle] 만 부른다.
 * method · 쿼리 · 본문 · 상태 코드 · 응답 본문 · Content-Type 만 넘기고, 앱에는 서비스 토큰과 운영자 표시 헤더만 더한다(쿠키 · Authorization 은 넘기지 않는다).
 * 리다이렉트는 따라가지 않는다. 앱의 401 · 403 은 502 — 어드민 웹이 자기 세션 문제로 오인하지 않게.
 */
class AdminServiceRelay(
    private val properties: () -> AdminServiceRelayProperties,
    private val access: OperatorAccess,
    private val audit: OperatorAuditLog,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 첫 요청 때 만든다 — 기동 때 만들지 않는다(콜드 스타트) */
    private val client: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()
    }

    /**
     * 권한 확인 → 허용 목록 → 본문 상한 → 넘기기. GET · HEAD 가 아니면 결과를 [OperatorAuditLog] 에 남긴다(본문은 남기지 않는다).
     * 목록 밖 경로는 이 경로들의 권한이 하나라도 있는 운영자에게만 404 — 아니면 403 이라 무엇이 열려 있는지 새지 않는다.
     */
    fun handle(authentication: Authentication?, request: HttpServletRequest, vararg routes: RelayRoute): ResponseEntity<ByteArray> {
        require(routes.isNotEmpty()) { "AdminServiceRelay.handle needs at least one RelayRoute" }
        // 익명 · 미인증 Authentication 은 호출자가 없는 것과 같다 → 401
        val operator = authentication?.takeIf { it.isAuthenticated && it !is AnonymousAuthenticationToken }?.let { auth ->
            OperatorRef(auth.name, auth.authorities.map { (it.authority ?: "").removePrefix("ROLE_") }.toSet())
        }
        val method = request.method
        val path = request.requestURI.removePrefix(request.contextPath)
        val match = routes.firstNotNullOfOrNull { it.resolve(method, path) }
        var status = 500   // 예상 밖 예외로 빠져나가면 기록에 500 으로 남는다
        try {
            if (match != null) {
                access.require(operator, match.permission)
            } else {
                val permissions = routes.flatMap { it.rules }.map { it.permission }.distinct()
                if (operator == null || permissions.none { access.has(operator, it) }) access.require(operator, permissions.first())
                throw notFound()
            }
            val settings = properties()
            if (!settings.configured()) throw notFound()   // 꺼져 있으면 본문을 읽지 않는다
            val limit = settings.maxRequestBytes.toBytes().coerceAtMost(Int.MAX_VALUE - 1L).toInt()
            val body = request.inputStream.readNBytes(limit + 1)
            if (body.size > limit) throw ApplicationException("Request body is too large", HttpStatus.PAYLOAD_TOO_LARGE, "Payload too large")
            val response = send(settings, match.target, operator!!.accountId, request, body)
            status = response.statusCode()
            return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .apply { response.headers().firstValue(HttpHeaders.CONTENT_TYPE).ifPresent { header(HttpHeaders.CONTENT_TYPE, it) } }
                .body(response.body())
        } catch (e: ApplicationException) {
            status = e.status.value()
            throw e
        } finally {
            if (operator != null && method != "GET" && method != "HEAD") record(operator.accountId, method, path, status)
        }
    }

    private fun send(
        settings: AdminServiceRelayProperties,
        target: String,
        operator: String,
        incoming: HttpServletRequest,
        body: ByteArray,
    ): HttpResponse<ByteArray> {
        val request = try {
            val query = incoming.queryString?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
            val uri = URI.create(settings.baseUrl.trim().trimEnd('/') + target + query)
            // 서비스 토큰이 평문으로 나가지 않게 — 루프백 http 만 로컬 개발용으로 열어 둔다
            if (uri.scheme != "https" && !(uri.scheme == "http" && uri.host in LOOPBACK)) throw badGateway("App api base url must be https")
            HttpRequest.newBuilder(uri)
                .timeout(settings.timeout)
                .header("X-Admin-Service-Token", settings.serviceToken.trim())
                .header("X-Admin-Operator", operator)
                .apply {
                    incoming.contentType?.let { header(HttpHeaders.CONTENT_TYPE, it) }
                    incoming.getHeader(HttpHeaders.ACCEPT)?.let { header(HttpHeaders.ACCEPT, it) }
                }
                .method(incoming.method, if (body.isEmpty()) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body))
                .build()
        } catch (e: IllegalArgumentException) {
            throw ApplicationException("Malformed relay request", HttpStatus.BAD_REQUEST, "Bad request")
        }
        val max = settings.maxResponseBytes.toBytes()
        val future = client.sendAsync(request) { Capped(max) }
        val response = try {
            future.get(settings.timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw timedOut()
        } catch (e: ExecutionException) {
            throw when (e.cause) {
                is HttpTimeoutException -> timedOut()
                is TooLarge -> badGateway("App api response is too large")
                else -> badGateway("App api is unreachable")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            throw badGateway("Interrupted")
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) throw ApplicationException("App api rejected the service credentials", REJECTED)
        return response
    }

    /** 기록이 실패해도 원래 응답을 덮지 않는다 */
    private fun record(operator: String, method: String, path: String, status: Int) {
        log.info("admin relay {} {} -> {} by {}", method, path, status, operator)
        runCatching {
            audit.record(
                OperatorAction(
                    actorId = operator,
                    action = "admin-relay.relayed",
                    targetType = "admin-relay",
                    targetId = path,
                    detail = mapOf("method" to method, "status" to status.toString()),
                    result = when (status) {
                        403 -> OperatorResult.DENIED   // 여기서의 403 은 권한 거절뿐 — 앱의 403 은 502 로 바꾼다
                        in 200..299 -> OperatorResult.SUCCESS
                        else -> OperatorResult.FAILED
                    },
                ),
            )
        }.onFailure { log.warn("admin relay audit failed: {}", it.toString()) }
    }

    private fun notFound() = ApplicationException("Not found", HttpStatus.NOT_FOUND, "Not found")

    private fun badGateway(message: String) = ApplicationException(message, HttpStatus.BAD_GATEWAY, "Bad gateway")

    private fun timedOut() = ApplicationException("App api timed out", HttpStatus.GATEWAY_TIMEOUT, "Gateway timeout")

    private class TooLarge : IOException("response too large")

    /** 상한을 넘으면 받기를 멈추고 실패한다 — 큰 응답을 메모리에 다 올리지 않는다 */
    private class Capped(private val max: Long) : HttpResponse.BodySubscriber<ByteArray> {
        private val result = CompletableFuture<ByteArray>()
        private val out = ByteArrayOutputStream()
        private var subscription: Flow.Subscription? = null

        override fun getBody() = result

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }

        override fun onNext(items: MutableList<ByteBuffer>) {
            for (buffer in items) {
                if (out.size() + buffer.remaining() > max) {
                    subscription?.cancel()
                    result.completeExceptionally(TooLarge())
                    return
                }
                out.write(ByteArray(buffer.remaining()).also { buffer.get(it) })
            }
        }

        override fun onError(throwable: Throwable) {
            result.completeExceptionally(throwable)
        }

        override fun onComplete() {
            result.complete(out.toByteArray())
        }
    }

    private companion object {
        val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")
        val REJECTED = SimpleErrorCode("ADMIN.APP_API_REJECTED", HttpStatus.BAD_GATEWAY, "Bad gateway")
    }
}
