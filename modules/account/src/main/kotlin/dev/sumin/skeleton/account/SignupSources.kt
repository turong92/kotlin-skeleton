package dev.sumin.skeleton.account

import dev.sumin.skeleton.account.events.AccountEvent
import dev.sumin.skeleton.account.events.AccountEventListener
import dev.sumin.skeleton.account.events.AccountEventType
import java.net.URLDecoder
import java.time.Instant
import java.util.Locale
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * 계정의 가입 출처(첫 접촉) — 첫 방문 때 프런트가 쿠키 [SignupSourceCookie.NAME] 에 담아 둔 UTM · 유입 호스트를 가입하는 요청에서 읽는다.
 * [source] 는 늘 있다: `utm_source`, 없으면 유입 호스트, 둘 다 없으면 [DIRECT]. 계정에 붙는 순간 그 계정의 개인정보다 — 계정을 지우면 같이 지운다.
 */
data class SignupSource(
    val source: String,
    val medium: String?,
    val campaign: String?,
    val referrerHost: String?,
) {
    companion object {
        const val DIRECT = "(direct)"
    }
}

/** 가입 출처 저장소 — 계정당 한 줄, 이미 있으면 처음 값을 지킨다(첫 접촉) */
interface SignupSourceStore {
    /** 줄을 새로 넣었으면 true, 이미 있었으면 false */
    fun saveIfAbsent(accountId: String, source: SignupSource, at: Instant): Boolean

    fun find(accountId: String): SignupSource?
}

/**
 * 쿠키 계약(react `@skeleton/marketing` 의 가입 출처 받기와 같이 바꾼다): 이름 `sk_signup_source`,
 * 값 `v=1&utm_source=…&utm_medium=…&utm_campaign=…&ref=<유입 호스트>` — 각 값은 `encodeURIComponent`, 없는 키는 빼고, 순서는 상관없다.
 * 서명하지 않는다(값은 누구나 주소에 붙일 수 있는 UTM 이라 서명이 지켜 줄 것이 없다) — 대신 서버가 다시 거른다:
 * 소문자로 · 값마다 [MAX_VALUE] 자 넘거나 `a-z 0-9 - _ .` 밖의 글자가 있으면 그 값만 버리고 · 호스트의 `www.` 를 뗀다.
 * 모르는 키(`gclid` · `fbclid` 같은 클릭 id 포함)는 풀지도 읽지도 않는다(깨져 있어도 상관없다). 아는 키의 값을 풀 수 없거나, 쿠키가 [MAX_COOKIE] 자를 넘거나 `v=1` 이 없거나 풀 수 없으면 「모름」(null) — [SignupSource.DIRECT] 가 아니다.
 */
object SignupSourceCookie {
    const val NAME = "sk_signup_source"
    const val MAX_VALUE = 100
    const val MAX_COOKIE = 512
    private val allowed = Regex("[a-z0-9._-]+")
    private val keys = setOf("v", "utm_source", "utm_medium", "utm_campaign", "ref")

    fun parse(raw: String?): SignupSource? {
        if (raw.isNullOrEmpty() || raw.length > MAX_COOKIE) return null
        val pairs = mutableMapOf<String, String>()
        for (part in raw.split('&')) {
            val key = part.substringBefore('=')
            if (key !in keys) continue   // 모르는 키는 풀지도 않는다 — 깨져 있어도 쿠키 전체를 버리지 않게
            val value = decode(part.substringAfter('=', "")) ?: return null
            pairs.putIfAbsent(key, value)
        }
        if (pairs["v"] != "1") return null
        val host = clean(pairs["ref"])?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
        val utmSource = clean(pairs["utm_source"])
        return SignupSource(utmSource ?: host ?: SignupSource.DIRECT, clean(pairs["utm_medium"]), clean(pairs["utm_campaign"]), host)
    }

    /** 지금 요청의 쿠키 값 — 요청 밖(기동 때 시드 · 잡)이면 null */
    fun fromCurrentRequest(): String? =
        (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request?.cookies?.firstOrNull { it.name == NAME }?.value

    private fun decode(value: String): String? =
        try { URLDecoder.decode(value, Charsets.UTF_8).takeIf { '\uFFFD' !in it } } catch (e: IllegalArgumentException) { null }

    private fun clean(value: String?): String? =
        value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length <= MAX_VALUE && allowed.matches(it) }
}

/**
 * `SIGN_UP` 을 듣고 그 요청의 가입 출처 쿠키를 저장한다(가입 사건은 요청 안에서 동기로 불린다 — 비밀번호 · 소셜 · 매직 링크).
 * 시드 계정(`seed=true`) · 운영자가 만든 계정(`ACCOUNT_CREATED_BY_ADMIN`) · 쿠키 없음 · 깨진 쿠키는 줄을 만들지 않는다.
 * `skeleton.account.signup-source.enabled=true` 이고 [SignupSourceStore] 가 있을 때만 등록된다 — 꺼져 있으면 쿠키를 읽지도 않는다.
 */
class SignupSourceListener(
    private val store: SignupSourceStore,
    private val cookie: () -> String? = SignupSourceCookie::fromCurrentRequest,
) : AccountEventListener {
    override fun on(event: AccountEvent) {
        if (event.type != AccountEventType.SIGN_UP || event.detail["seed"] == "true") return
        val accountId = event.accountId ?: return
        val source = SignupSourceCookie.parse(cookie()) ?: return
        store.saveIfAbsent(accountId, source, event.at)
    }
}
