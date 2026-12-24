package dev.sumin.skeleton.common.content

/**
 * 사용자가 쓴 글에서 저장하지 않을 글자를 지운다: 줄바꿈 · 탭 외의 제어문자(NUL 포함 - PostgreSQL 은 저장하지 못한다)와
 * 양방향 덮어쓰기 문자(U+202A–202E, U+2066–2069 — 글자 순서를 속이는 데 쓰인다). 앞뒤 공백도 지운다.
 */
object UserText {
    /** [multiline] 이 거짓이면 줄바꿈 · 탭을 빈칸으로 바꿔 한 줄로 만든다. null 은 빈 문자열 */
    fun clean(raw: String?, multiline: Boolean): String {
        val normalised = (raw ?: "").replace("\r\n", "\n").replace('\r', '\n')
        val sb = StringBuilder(normalised.length)
        normalised.codePoints().forEach { cp ->
            when {
                cp == '\n'.code -> sb.append(if (multiline) "\n" else " ")
                cp == '\t'.code -> sb.append(if (multiline) "\t" else " ")
                Character.isISOControl(cp) -> Unit
                cp in 0x202A..0x202E || cp in 0x2066..0x2069 -> Unit
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString().trim()
    }
}
