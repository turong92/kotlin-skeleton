package dev.sumin.skeleton.common.web

import dev.sumin.skeleton.common.ApiError
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.TraceIdFilter
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import org.slf4j.MDC
import org.springframework.http.MediaType
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper

/**
 * 원점 앞에 무엇이 있나. `skeleton.web.client-ip.mode`:
 *
 * - **(설정 안 함)**: 지금까지의 동작 — 서블릿 계층이 보고하는 `remoteAddr` 를 그대로 쓴다. `skeleton.web.forwarded-headers.enabled`(기본 켜짐)의
 *   `ForwardedHeaderFilter` 가 `X-Forwarded-For` · `Forwarded: for=` 로 `remoteAddr` 를 **덮어쓰므로, 직접 붙은 누구든 자기 IP 를 고른다**
 *   (한도 키 우회). 프록시 뒤에서는 그나마 실제 클라이언트가 보이므로 기본을 바꾸지 않았다 — 공개 서비스는 아래 중 하나를 명시한다.
 * - [DIRECT]: 앞에 프록시가 없다. 헤더를 하나도 믿지 않고 소켓 피어 주소가 클라이언트.
 * - [PROXY]: 믿는 프록시(같은 호스트의 리버스 프록시 등)가 `X-Forwarded-For` 에 피어 주소를 **덧붙인다**. 오른쪽부터 믿는 홉을 건너뛴 첫 주소.
 *   `CF-Connecting-IP` 는 보지 않는다.
 * - [CLOUDFLARE]: 원점에 **인증돼** Cloudflare(우리 영역)만 닿는다 — Cloudflare Tunnel(원점 포트 비공개) 또는 영역 전용 인증서를 검사하는 프록시.
 *   믿는 프록시에서 온 요청의 `CF-Connecting-IP`. 없거나 틀리면 [PROXY] 규칙.
 */
enum class ClientIpMode {
    DIRECT, PROXY, CLOUDFLARE,

    /**
     * 엣지(Cloudflare Worker 등)가 원점 비밀 헤더 `X-Origin-Auth` 를 싣는다 — 원점은 그 SHA-256 이 `edge-secret-sha256` 목록에 있을 때만 요청을 받고(아니면 403),
     * 그때만 `CF-Connecting-IP` · `CF-IPCountry` 를 읽는다. 소켓 피어 · `trusted-proxies` 는 보지 않는다(공개 주소로 직접 붙는 Cloud Run 같은 곳).
     * 세 헤더 이름은 `origin-auth-header` · `client-ip-header` · `country-header` 로 바꿀 수 있다(Cloudflare 가 아닌 엣지).
     * [EdgeSecretExemptPaths] 의 POST 경로와 GET · HEAD `/health`(플랫폼 기동 확인) 만 비밀 없이 통과하되 CF 헤더는 믿지 않는다.
     */
    EDGE_SECRET,
}

/**
 * 요청 한 건의 클라이언트 — [ip] 는 감사 · 사람 확인(`remoteip`)용, [limitKey] 는 요청 한도 · 중복 키(IPv6 는 /64).
 * [country] 는 엣지가 붙인 접속 나라(기본 `CF-IPCountry`, ISO-3166 두 글자 대문자) - **[ClientIpMode.CLOUDFLARE] 이고 피어가 믿는 프록시일 때, 또는 [ClientIpMode.EDGE_SECRET] 이고
 * 원점 비밀이 맞을 때만** 읽는다(아니면 헤더를 누구든 쓸 수 있다). 모르면 null.
 */
data class ClientAddress(val ip: String, val limitKey: String, val country: String? = null)

/**
 * `request.remoteAddr` 대신 부르는 한 곳 — platform rate limit · redis-rate-limit · idempotency 의 익명 범위가 모두 여기를 지난다.
 *
 * mode 를 정했다면 [ClientIpFilter] 가 `ForwardedHeaderFilter` **앞에서** 한 번 풀어 요청 속성에 둔다 — 그 필터가 `remoteAddr` 와 전달 헤더를
 * 바꾸거나 지우기 전의 소켓 피어 · 헤더가 필요해서다. 규칙:
 *
 * 1. [ClientIpMode.DIRECT] 이거나 피어가 믿는 프록시가 아니면 헤더를 보지 않는다. Cloudflare 범위 주소도 믿지 않는다:
 *    Workers `connect()` · WARP 로 누구든 Cloudflare 주소에서 원점에 붙을 수 있다.
 * 2. [ClientIpMode.CLOUDFLARE] 면 `CF-Connecting-IP` 가 IP 모양일 때 그것.
 * 3. 아니면 `X-Forwarded-For` 를 오른쪽부터 걸으며 믿는 프록시를 건너뛴다. 처음 만난 믿지 않는 주소가 클라이언트.
 *    IP 모양이 아닌 항목에서 멈추고 바로 오른쪽 홉을 쓴다(DNS 조회를 하지 않는다).
 */
class ClientIps(props: WebProperties.ClientIp = WebProperties.ClientIp()) {
    private val mode: ClientIpMode? = props.mode
    private val proxies: List<Cidr> = props.trustedProxies.map(String::trim).filter(String::isNotEmpty).map(Cidr::parse)

    private val edgeHashes: List<ByteArray> = if (mode != ClientIpMode.EDGE_SECRET) emptyList() else props.edgeSecretSha256.map(String::trim).map { hash ->
        require(SHA256_HEX.matches(hash)) {
            "skeleton.web.client-ip.edge-secret-sha256 entries must be 64 lower-case hex characters (the SHA-256 of the origin secret)"
        }
        hexBytes(hash)
    }

    private val originAuthHeader = props.originAuthHeader.trim()
    private val clientIpHeader = props.clientIpHeader.trim()
    private val edgeCountryHeader = props.countryHeader.trim()

    init {
        require(mode == null || mode == ClientIpMode.DIRECT || mode == ClientIpMode.EDGE_SECRET || proxies.isNotEmpty()) {
            "skeleton.web.client-ip.mode=${mode?.name?.lowercase()} needs skeleton.web.client-ip.trusted-proxies"
        }
        require(mode != ClientIpMode.EDGE_SECRET || edgeHashes.size in 1..2) {
            "skeleton.web.client-ip.mode=edge-secret needs one or two skeleton.web.client-ip.edge-secret-sha256 entries"
        }
        if (mode == ClientIpMode.EDGE_SECRET) {
            // 헤더 이름은 HTTP token(RFC 7230 tchar)이고 셋이 서로 달라야 한다(대소문자 무시) - 같으면 비밀이 주소 · 나라로 읽힌다
            val names = listOf("origin-auth-header" to originAuthHeader, "client-ip-header" to clientIpHeader, "country-header" to edgeCountryHeader)
            names.forEach { (name, value) ->
                require(value.isNotEmpty()) { "skeleton.web.client-ip.$name must not be blank" }
                require(HEADER_TOKEN.matches(value)) { "skeleton.web.client-ip.$name must be an HTTP header name (RFC 7230 token)" }
            }
            names.forEachIndexed { i, (name, value) ->
                names.drop(i + 1).firstOrNull { it.second.equals(value, ignoreCase = true) }?.let { (other, _) ->
                    throw IllegalArgumentException("skeleton.web.client-ip.$name and skeleton.web.client-ip.$other must be different headers")
                }
            }
        }
    }

    /** 접속 나라를 읽는 헤더 — 응답이 나라로 갈리면 `Vary` 에 이 이름을 싣는다. [ClientIpMode.EDGE_SECRET] 만 `country-header` 를 따르고 나머지는 `CF-IPCountry` */
    val countryHeader: String get() = if (mode == ClientIpMode.EDGE_SECRET) edgeCountryHeader else CF_IP_COUNTRY

    /** [ClientIpMode.EDGE_SECRET] 인가 — [ClientIpFilter] 가 관문을 세운다 */
    val edgeSecret: Boolean get() = mode == ClientIpMode.EDGE_SECRET

    /**
     * 요청의 원점 비밀 헤더(기본 `X-Origin-Auth`)가 목록의 해시 중 하나로 풀리나. 헤더가 없거나 둘 이상이거나 비었거나 [MAX_ORIGIN_HEADER] 자를 넘으면 해시하지 않고 거절한다.
     * 해시 비교는 상수 시간이다 — 값은 어디에도 남기지 않는다.
     */
    fun originAuthorized(request: HttpServletRequest): Boolean {
        val values = request.getHeaders(originAuthHeader)?.toList().orEmpty()
        val value = values.singleOrNull() ?: return false
        if (value.isBlank() || value.length > MAX_ORIGIN_HEADER) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        // 둘 다 끝까지 비교한다 (먼저 맞는 쪽에서 멈추지 않는다)
        return edgeHashes.map { MessageDigest.isEqual(digest, it) }.fold(false) { acc, ok -> acc or ok }
    }

    /** mode 가 정해졌을 때만 [ClientIpFilter] 가 필요하다 */
    val configured: Boolean get() = mode != null

    fun describe(): String = when (mode) {
        null -> "unset (remoteAddr as the servlet layer reports it; ForwardedHeaderFilter lets any caller choose it)"
        ClientIpMode.DIRECT -> "direct (no forwarding header is trusted)"
        ClientIpMode.EDGE_SECRET -> "edge-secret ($clientIpHeader, $edgeCountryHeader believed only with a valid $originAuthHeader; ${edgeHashes.size} secret hash(es))"
        else -> "${mode.name.lowercase()} (trusted proxies ${proxies.joinToString(",")})"
    }

    fun of(request: HttpServletRequest): ClientAddress =
        request.getAttribute(ATTRIBUTE) as? ClientAddress ?: resolve(request)

    /** 요청 속성을 보지 않고 풀어 낸다 — [ClientIpFilter] 가 부른다 */
    fun resolve(request: HttpServletRequest): ClientAddress {
        if (mode == null) return raw(request.remoteAddr)
        val remote = literal(request.remoteAddr) ?: return raw(request.remoteAddr)
        if (mode == ClientIpMode.EDGE_SECRET) {
            if (!originAuthorized(request)) return address(remote)
            // 같은 이름 헤더가 여럿이면(엣지가 덮어쓰지 않고 덧붙인 경우 포함) 어느 값이 엣지 것인지 알 수 없다 - 정확히 하나일 때만 믿는다
            val country = countryOf(singleHeader(request, edgeCountryHeader))
            return address(literal(singleHeader(request, clientIpHeader)) ?: remote, country)
        }
        if (mode == ClientIpMode.DIRECT || !trusted(remote)) return address(remote)
        if (mode == ClientIpMode.CLOUDFLARE) {
            val country = countryOf(request.getHeader(CF_IP_COUNTRY))
            literal(request.getHeader(CF_CONNECTING_IP))?.let { return address(it, country) }
            return resolveChain(request, remote).copy(country = country)
        }
        return resolveChain(request, remote)
    }

    private fun singleHeader(request: HttpServletRequest, name: String): String? =
        request.getHeaders(name)?.toList().orEmpty().singleOrNull()

    /** Cloudflare 의 「모름」(`XX`) · Tor(`T1`) 은 나라가 아니다 */
    private fun countryOf(header: String?): String? =
        header?.trim()?.uppercase()?.takeIf { COUNTRY.matches(it) && it != "XX" }

    private fun resolveChain(request: HttpServletRequest, remote: InetAddress): ClientAddress {
        var last = remote
        val chain = request.getHeaders(FORWARDED_FOR)?.toList().orEmpty().flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty)
        for (entry in chain.asReversed()) {
            val hop = literal(entry) ?: break
            if (!trusted(hop)) return address(hop)
            last = hop
        }
        return address(last)
    }

    private fun trusted(ip: InetAddress) = proxies.any { it.contains(ip) }

    /** 모드가 없거나 주소 글자가 아닐 때 — IP 글자면 정규 표기로, 아니면 그대로(최대 64자) */
    private fun raw(value: String?): ClientAddress = ((literal(value)?.let(::canonical)) ?: (value ?: "unknown").take(64)).let { ClientAddress(it, it) }

    private fun address(ip: InetAddress, country: String? = null): ClientAddress {
        val text = canonical(ip)
        val key = if (ip is Inet6Address) canonical(InetAddress.getByAddress(ip.address.copyOf(8) + ByteArray(8))) + "/64" else text
        return ClientAddress(text, key, country)
    }

    private class Cidr(val network: ByteArray, val prefix: Int, private val text: String) {
        fun contains(ip: InetAddress): Boolean {
            val bytes = ip.address
            if (bytes.size != network.size) return false
            var bits = prefix
            for (i in bytes.indices) {
                if (bits <= 0) return true
                val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
                if ((bytes[i].toInt() and mask) != (network[i].toInt() and mask)) return false
                bits -= 8
            }
            return true
        }

        override fun toString() = text

        companion object {
            fun parse(value: String): Cidr {
                val (host, bits) = value.split('/', limit = 2).let { it[0] to it.getOrNull(1) }
                val ip = literal(host) ?: throw IllegalArgumentException("skeleton.web.client-ip.trusted-proxies entry is not an IP: '${value.take(60)}'")
                val max = ip.address.size * 8
                val prefix = bits?.toIntOrNull() ?: if (bits == null) max else -1
                require(prefix in 0..max) { "skeleton.web.client-ip.trusted-proxies prefix length is wrong: '${value.take(60)}'" }
                return Cidr(ip.address, prefix, value)
            }
        }
    }

    companion object {
        /** [ClientIpFilter] 가 풀어 낸 [ClientAddress] 를 두는 요청 속성 */
        const val ATTRIBUTE = "dev.sumin.skeleton.clientAddress"
        const val FORWARDED_FOR = "X-Forwarded-For"
        const val CF_CONNECTING_IP = "CF-Connecting-IP"
        const val CF_IP_COUNTRY = "CF-IPCountry"
        const val ORIGIN_AUTH = "X-Origin-Auth"
        private const val MAX_ORIGIN_HEADER = 8192
        private val SHA256_HEX = Regex("[0-9a-f]{64}")
        private val HEADER_TOKEN = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        private fun hexBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        private val COUNTRY = Regex("[A-Z]{2}")
        private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private val IPV4_PORT = Regex("^(\\d{1,3}(\\.\\d{1,3}){3}):\\d{1,5}$")
        private val IPV6 = Regex("^[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*$")

        /**
         * 사람이 읽는 정규 표기 (RFC 5952) — IPv4 는 점 표기, IPv6 는 소문자 · 앞자리 0 없이 · **가장 긴** 0 그룹 연속(둘 이상, 같으면 앞쪽)을 `::` 로.
         * 서블릿 컨테이너(Tomcat)가 주는 `0:0:0:0:0:0:0:1` 같은 풀어 쓴 꼴이 세션 목록 · 한도 키 · 감사 기록에 그대로 나가지 않게 — 저장 · 응답 · 한도가 **같은 표기**를 쓰도록 이 한 곳에서 만든다.
         */
        fun canonical(ip: InetAddress): String {
            if (ip !is Inet6Address) return ip.hostAddress
            val groups = IntArray(8) { ((ip.address[it * 2].toInt() and 0xFF) shl 8) or (ip.address[it * 2 + 1].toInt() and 0xFF) }
            var bestStart = -1; var bestLen = 0
            var i = 0
            while (i < 8) {
                if (groups[i] != 0) { i++; continue }
                var j = i
                while (j < 8 && groups[j] == 0) j++
                if (j - i > bestLen) { bestStart = i; bestLen = j - i }
                i = j
            }
            if (bestLen < 2) return groups.joinToString(":") { Integer.toHexString(it) }
            val head = groups.take(bestStart).joinToString(":") { Integer.toHexString(it) }
            val tail = groups.drop(bestStart + bestLen).joinToString(":") { Integer.toHexString(it) }
            return "$head::$tail"
        }

        /** IP 글자만 주소로 — 이름이면 null(조회하지 않는다). `1.2.3.4:80` · `[::1]:443` 의 포트는 뗀다 */
        fun literal(value: String?): InetAddress? {
            var text = value?.trim().orEmpty()
            if (text.isEmpty() || text.length > 64) return null
            if (text.startsWith("[")) text = text.substringAfter('[').substringBefore(']')
            IPV4_PORT.matchEntire(text)?.let { text = it.groupValues[1] }
            val ok = IPV4.matches(text) && text.split('.').all { it.toInt() <= 255 } || IPV6.matches(text)
            if (!ok) return null
            return runCatching { InetAddress.getByName(text) }.getOrNull()?.takeIf { it is Inet4Address || it is Inet6Address }
        }
    }
}

/**
 * `ForwardedHeaderFilter` 가 `remoteAddr` · 전달 헤더를 바꾸기 전에 클라이언트를 풀어 요청 속성([ClientIps.ATTRIBUTE])에 둔다.
 * [ClientIpMode.EDGE_SECRET] 이면 관문도 된다 — 원점 비밀이 맞지 않고 [exemptPaths] 의 POST 경로도, GET · HEAD `/health` 도 아니면 403(값 · 해시는 응답과 로그에 싣지 않는다).
 */
class ClientIpFilter(
    private val clientIps: ClientIps,
    private val objectMapper: ObjectMapper = ObjectMapper(),
    private val exemptPaths: EdgeSecretExemptPaths = EdgeSecretExemptPaths { emptySet() },
) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain) {
        if (!clientIps.configured) { // mode 를 정하지 않았다 - 지금까지와 같다
            filterChain.doFilter(request, response)
            return
        }
        if (clientIps.edgeSecret && !clientIps.originAuthorized(request) && !exempt(request)) {
            reject(response)
            return
        }
        request.setAttribute(ClientIps.ATTRIBUTE, clientIps.resolve(request))
        filterChain.doFilter(request, response)
    }

    private fun exempt(request: HttpServletRequest) =
        (request.method == "POST" && request.requestURI in exemptPaths.paths()) ||
            ((request.method == "GET" || request.method == "HEAD") && request.requestURI == HEALTH_PATH)

    private companion object {
        // 플랫폼(Cloud Run startup probe 등)이 비밀 없이 직접 부른다. 엣지도 이 경로는 열어 둔다(deploy/cloudrun/worker.js) — 숨길 것이 없다
        const val HEALTH_PATH = "/health"
    }

    private fun reject(response: HttpServletResponse) {
        response.status = PlatformErrorCode.FORBIDDEN.status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        objectMapper.writeValue(
            response.outputStream,
            ApiError(
                code = PlatformErrorCode.FORBIDDEN.code,
                title = PlatformErrorCode.FORBIDDEN.title,
                status = PlatformErrorCode.FORBIDDEN.status.value(),
                detail = "Origin authentication failed.",
                traceId = MDC.get(TraceIdFilter.MDC_KEY),
                spanId = MDC.get(TraceIdFilter.MDC_SPAN_ID_KEY),
            ),
        )
    }
}

