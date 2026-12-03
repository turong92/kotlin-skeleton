package dev.sumin.skeleton.screening

import java.text.Normalizer

/**
 * 검사용 글 다듬기. 사전어와 사용자 글을 같은 방식으로 줄여 비교한다 - 공백 · 기호 · 안 보이는 글자 · 전각 · 대소문자를 없애고, 흩어진 자모는 음절로 모은다.
 * [views] 는 비틀어 쓴 말(사이에 낀 숫자 · 글자, 숫자 모양 치환, 긴 반복)을 풀어 본 보기들이다.
 */
object ScreenText {
    private val FILLERS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0)

    /** 한글 사이에 낀 숫자 · 영문 1~2자. 뒤에 단위처럼 쓰이는 글자(3살 · 12분 · 2번 …)가 오면 지우지 않는다 */
    private val GLUED = Regex("(?<=[가-힣])[a-z0-9]{1,2}(?=[가-힣])(?![살시분개명번년월일원세째층호동도회장잔병마리권대])", RegexOption.IGNORE_CASE)
    private val LONG_RUN = Regex("(.)\\1{2,}")

    private val SWAPS = mapOf('1' to 'ㅣ', 'l' to 'ㅣ', 'i' to 'ㅣ', '0' to 'ㅇ', 'o' to 'ㅇ')

    private const val LEADS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private const val VOWELS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
    private val TAILS = "ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ".let { "\u0000$it" }
    private val DOUBLE_VOWELS = mapOf(
        ('ㅗ' to 'ㅏ') to 'ㅘ', ('ㅗ' to 'ㅐ') to 'ㅙ', ('ㅗ' to 'ㅣ') to 'ㅚ',
        ('ㅜ' to 'ㅓ') to 'ㅝ', ('ㅜ' to 'ㅔ') to 'ㅞ', ('ㅜ' to 'ㅣ') to 'ㅟ', ('ㅡ' to 'ㅣ') to 'ㅢ',
    )

    fun normalize(text: String): String = compose(strip(text))

    /** 같은 글의 여러 보기(중복 없이). 첫 보기가 [normalize] 와 같다 */
    fun views(text: String): List<String> {
        val plain = strip(text)
        return listOf(
            plain,
            strip(GLUED.replace(text, "")),
            swapNearHangul(plain),
            strip(LONG_RUN.replace(text) { it.groupValues[1] }),
        ).map(::compose).distinct()
    }

    private fun isCompatJamo(c: Int) = c in 0x3131..0x3163

    /** 호환 자모는 NFKC 가 초성 · 종성으로 바꿔 버리므로 그대로 두고, 나머지만 NFKC + 소문자 */
    private fun strip(text: String): String {
        val out = StringBuilder()
        val run = StringBuilder()
        fun flush() {
            if (run.isEmpty()) return
            Normalizer.normalize(run, Normalizer.Form.NFKC).lowercase().codePoints().forEach { if (keep(it)) out.appendCodePoint(it) }
            run.setLength(0)
        }
        text.codePoints().forEach {
            if (isCompatJamo(it)) { flush(); out.appendCodePoint(it) } else run.appendCodePoint(it)
        }
        flush()
        return out.toString()
    }

    private fun keep(cp: Int) = cp !in FILLERS && Character.isLetterOrDigit(cp)

    private fun isHangul(c: Char) = c in '가'..'힣' || isCompatJamo(c.code)

    /** 숫자 · 영문이 자모 모양으로 쓰인 것(ㅆ1발 → ㅆㅣ발) - 한글 바로 옆일 때만 바꾼다 */
    private fun swapNearHangul(s: String): String {
        val sb = StringBuilder(s)
        for (i in s.indices) {
            val to = SWAPS[s[i]] ?: continue
            if ((i > 0 && isHangul(s[i - 1])) || (i < s.lastIndex && isHangul(s[i + 1]))) sb.setCharAt(i, to)
        }
        return sb.toString()
    }

    /** 흩어진 자모를 음절로 모은다. 받침 자리 자모 뒤에 모음이 오면 그 자모는 다음 글자의 초성이다 */
    private fun compose(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val lead = LEADS.indexOf(c)
            if (lead >= 0 && i + 1 < s.length && VOWELS.indexOf(s[i + 1]) >= 0) {
                var vowel = s[i + 1]
                var next = i + 2
                if (next < s.length) DOUBLE_VOWELS[vowel to s[next]]?.let { vowel = it; next++ }
                val (tail, after) = tailAt(s, next)
                out.append(syllable(lead, VOWELS.indexOf(vowel), tail))
                i = after
            } else if (c in '가'..'힣' && (c - '가') % 28 == 0) {
                val (tail, after) = tailAt(s, i + 1)
                out.append(if (tail > 0) (c.code + tail).toChar() else c)
                i = after
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** [at] 에 받침으로 쓸 자모가 있고 그 뒤가 모음이 아니면 (받침 번호, 다음 위치) */
    private fun tailAt(s: String, at: Int): Pair<Int, Int> {
        if (at >= s.length) return 0 to at
        val tail = TAILS.indexOf(s[at])
        if (tail <= 0) return 0 to at
        if (at + 1 < s.length && VOWELS.indexOf(s[at + 1]) >= 0) return 0 to at
        return tail to at + 1
    }

    private fun syllable(lead: Int, vowel: Int, tail: Int): Char = (0xAC00 + (lead * 21 + vowel) * 28 + tail).toChar()
}
