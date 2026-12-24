package dev.sumin.skeleton.common

import java.time.Instant
import java.util.Base64

/**
 * 「시각 · id」 순서 목록의 커서 글자 — 불투명한 글자 하나(`[<종류>.]<시각 마이크로초>.<id>` 를 URL 안전 base64 로). 시각은 마이크로초까지다(두 DB 의 시각 정밀도).
 * 앱이 다음 쪽 커서를 들고 있으므로 **글자 모양을 바꾸지 않는다**. 종류(`kind`)를 주면 한 목록의 커서를 다른 목록에 쓸 때 거절된다.
 */
object TimeIdCursor {
    /** 두 DB 가 저장하는 시각의 범위 안(1970 ~ 9999년) — 밖의 값은 질의에서 오류가 되어 500 이 되므로 여기서 400 으로 끊는다 */
    private const val MAX_SECONDS = 253_402_300_799L
    private const val MAX_MICROS = MAX_SECONDS * 1_000_000L
    private val ID_SHAPE = Regex("[A-Za-z0-9_-]+")

    fun encode(at: Instant, id: String, kind: String? = null): String {
        val micros = at.epochSecond * 1_000_000 + at.nano / 1_000
        return Base64.getUrlEncoder().withoutPadding().encodeToString("${prefix(kind)}$micros.$id".toByteArray(Charsets.UTF_8))
    }

    /** 비어 있으면 `null`(첫 쪽). 읽을 수 없거나 시각이 범위 밖이거나 id 에 영문 · 숫자 · `_` · `-` 밖의 글자가 있으면 [invalid] */
    fun decode(text: String?, maxIdLength: Int = 64, kind: String? = null): Pair<Instant, String>? {
        if (text.isNullOrBlank()) return null
        val raw = try {
            String(Base64.getUrlDecoder().decode(text), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw invalid()
        }
        if (!raw.startsWith(prefix(kind))) throw invalid()
        val parts = raw.removePrefix(prefix(kind)).split('.', limit = 2)
        if (parts.size != 2 || parts[1].length > maxIdLength || !ID_SHAPE.matches(parts[1])) throw invalid()
        val micros = parts[0].toLongOrNull()?.takeIf { it in 0..MAX_MICROS } ?: throw invalid()
        return Instant.ofEpochSecond(micros / 1_000_000, micros % 1_000_000 * 1_000) to parts[1]
    }

    /** 글자 모양이 다른 커서(`Instant.parse` 로 읽는 것)도 같은 까닭으로 묻는다 — 밖의 시각은 질의에서 500 이 된다 */
    fun storable(at: Instant): Boolean = at in Instant.EPOCH..Instant.ofEpochSecond(MAX_SECONDS)

    /** `400 VALIDATION_FAILED`(field `cursor`) */
    fun invalid() = FieldValidationException("cursor", "Pattern", "cursor is not one this list gave out")

    private fun prefix(kind: String?) = if (kind == null) "" else "$kind."
}
