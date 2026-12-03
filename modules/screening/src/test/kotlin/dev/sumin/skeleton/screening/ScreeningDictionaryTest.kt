package dev.sumin.skeleton.screening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScreenTextTest {
    @Test
    fun `spaces symbols zero-width and full-width forms do not hide a word`() {
        assertEquals("시발", ScreenText.normalize("시 . 발"))
        assertEquals("abc", ScreenText.normalize("ＡＢＣ"))
        assertEquals("시발", ScreenText.normalize("시​발"))
    }

    @Test
    fun `ordinary words keep their letters`() =
        assertEquals("오늘은좀지쳤다", ScreenText.normalize("오늘은 좀 지쳤다."))
}

/** 비틀어 쓴 말(자모 분리 · 숫자/영문 치환 · 반복 · 끼워 넣기)도 잡고, 평범한 글은 안 건드린다 */
class ScreenTwistTest {
    private val dict = ScreeningDictionary(mapOf("block" to listOf("번개탄", "씨발", "병신")))

    private fun hits(text: String) = dict.check(text).hits("block")

    @Test
    fun `separated jamo are put back together`() {
        assertEquals(listOf("번개탄"), hits("ㅂㅓㄴㄱㅐㅌㅏㄴ"))
        assertEquals(listOf("번개탄"), hits("ㅂ ㅓ ㄴ . ㄱ ㅐ ㅌ ㅏ ㄴ"))
        assertEquals(listOf("병신"), hits("ㅂㅕㅇ신"))
        assertEquals(listOf("씨발"), hits("ㅆㅣㅂㅏㄹ"))
    }

    @Test
    fun `digits and letters swapped in or squeezed between hangul do not hide a word`() {
        assertEquals(listOf("씨발"), hits("ㅆ1발"))
        assertEquals(listOf("씨발"), hits("씨1발"))
        assertEquals(listOf("씨발"), hits("씨0발"))
        assertEquals(listOf("병신"), hits("병a신"))
    }

    @Test
    fun `repeated letters and inserted symbols do not hide a word`() {
        assertEquals(listOf("씨발"), hits("씨씨발발"))
        assertEquals(listOf("병신"), hits("병~~병!!신신"))
        assertEquals(listOf("번개탄"), hits("번.개.탄!!!"))
        assertEquals(listOf("번개탄"), hits("번번번개개개탄탄탄"))
    }

    @Test
    fun `ordinary sentences with digits, jamo and repeats pass`() {
        listOf(
            "오늘 3시 12분에 10000보 걸었다", "2026-11-07 월요일", "3,000원짜리 커피를 마셨다",
            "ㅋㅋㅋㅋ 오늘 진짜 웃겼다 ㅠㅠ", "ㅎㅎ 아이스크림 1개 먹었다", "버스 15번 타고 발표 준비했다",
            "아아아아 졸려", "ㅇㅇ 알겠어 ㅇㅋ", "병원 갔다가 신발 샀다",
        ).forEach { assertEquals(emptyList(), hits(it), it) }
    }

    @Test
    fun `the twist views never bridge a space or a unit word, and the plain view can be asked for alone`() {
        val d = ScreeningDictionary(mapOf("crisis" to listOf("자살")))
        listOf("그 남자 3살 많아", "그 남자3살 많아", "아기 모자 2살용", "유자 3살 먹었다").forEach { assertEquals(emptyList(), d.check(it).hits("crisis"), it) }
        val wish = ScreeningDictionary(mapOf("crisis" to listOf("죽고싶")))
        assertEquals(listOf("죽고싶"), wish.check("죽1고싶").hits("crisis"))
        assertEquals(emptyList(), wish.check("죽1고싶", deep = false).hits("crisis"))
    }

    @Test
    fun `terms with doubled letters still match plain text and are not widened by squeezing`() {
        val d = ScreeningDictionary(mapOf("block" to listOf("빠빠빠")))
        assertEquals(emptyList(), d.check("아빠랑 갔다").hits("block"))
        assertEquals(listOf("빠빠빠"), d.check("빠빠빠").hits("block"))
    }
}

class ScreeningDictionaryTest {
    private val dict = ScreeningDictionary(mapOf("block" to listOf("시발", "무료상담"), "crisis" to listOf("죽고싶")))

    @Test
    fun `a term is found even when spaced out`() =
        assertEquals(listOf("시발"), dict.check("시 . 발 진짜").hits("block"))

    @Test
    fun `each kind is its own list`() {
        val r = dict.check("요즘 죽고 싶다는 생각이 들어")
        assertEquals(listOf("죽고싶"), r.hits("crisis"))
        assertTrue(r.hits("block").isEmpty())
        assertEquals(setOf("crisis"), r.hits.keys)
    }

    @Test
    fun `invisible hangul fillers do not hide a word`() {
        listOf('ᅟ', 'ᅠ', 'ㅤ', 'ﾠ').forEach {
            assertEquals(listOf("시발"), dict.check("시${it}발").hits("block"), "filler U+%04X".format(it.code))
        }
    }

    @Test
    fun `a plain text passes every list`() {
        val r = dict.check("오늘은 좀 지쳤다")
        assertTrue(r.isClean)
        assertEquals(emptyList(), r.hits("block"))
    }

    @Test
    fun `terms are stored normalized and a blank one is dropped`() {
        val d = ScreeningDictionary(mapOf("block" to listOf("무 료 상담", " . ")))
        assertEquals(listOf("무료상담"), d.check("무료상담 받아가세요").hits("block"))
    }

    @Test
    fun `replace swaps every list at once`() {
        dict.replace(mapOf("block" to listOf("새말")))
        assertTrue(dict.check("시발").isClean)
        assertEquals(listOf("새말"), dict.check("새 말").hits("block"))
    }
}
