package dev.sumin.skeleton.common

import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 이미 나간 커서 글자는 앱이 들고 있다 - 아래 글자는 도우미로 만들지 않고 그대로 박아 둔 것이다 */
class TimeIdCursorTest {
    private val at = Instant.parse("2025-12-25T00:00:00.123456Z")

    @Test
    fun `a cursor already handed out keeps its text and is still read`() {
        // 1766620800123456.led_abc-1
        assertEquals("MTc2NjYyMDgwMDEyMzQ1Ni5sZWRfYWJjLTE", TimeIdCursor.encode(at, "led_abc-1"))
        assertEquals(at to "led_abc-1", TimeIdCursor.decode("MTc2NjYyMDgwMDEyMzQ1Ni5sZWRfYWJjLTE"))
        // o.1766620800123456.ord_abc-1
        assertEquals("by4xNzY2NjIwODAwMTIzNDU2Lm9yZF9hYmMtMQ", TimeIdCursor.encode(at, "ord_abc-1", kind = "o"))
        assertEquals(at to "ord_abc-1", TimeIdCursor.decode("by4xNzY2NjIwODAwMTIzNDU2Lm9yZF9hYmMtMQ", kind = "o"))
        // w.1766620800123456.42
        assertEquals(at to "42", TimeIdCursor.decode("dy4xNzY2NjIwODAwMTIzNDU2LjQy", kind = "w"))
    }

    @Test
    fun `both ends of the storable range are read and nothing past them`() {
        val last = Instant.parse("9999-12-31T23:59:59Z")
        for (edge in listOf(Instant.EPOCH, last)) {
            assertEquals(edge to "x", TimeIdCursor.decode(TimeIdCursor.encode(edge, "x")))
            assertEquals(true, TimeIdCursor.storable(edge))
        }
        for (outside in listOf(Instant.EPOCH.minusNanos(1_000), last.plusNanos(1_000))) {
            assertFailsWith<FieldValidationException> { TimeIdCursor.decode(TimeIdCursor.encode(outside, "x")) }
            assertEquals(false, TimeIdCursor.storable(outside))
        }
    }

    @Test
    fun `no cursor is the first page and time is cut to microseconds`() {
        assertNull(TimeIdCursor.decode(null))
        assertNull(TimeIdCursor.decode(" "))
        assertEquals(at to "x", TimeIdCursor.decode(TimeIdCursor.encode(at.plusNanos(999), "x")))
    }

    @Test
    fun `a cursor this list did not give out is refused with the same field and code`() {
        fun text(raw: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())
        val bad = listOf(
            "not a cursor", text("x"), text("abc.id"), text("1766620800123456."), text("-1.id"), text("9223372036854775807.id"),
            text("1766620800123456.id\u0000x"), text("1766620800123456.a.b"), text("1766620800123456." + "a".repeat(65)),
            text("o.1766620800123456.id"),
        )
        bad.forEach { given ->
            val e = assertFailsWith<FieldValidationException>(given) { TimeIdCursor.decode(given) }
            assertEquals(listOf("cursor", "Pattern", "cursor is not one this list gave out"), listOf(e.field, e.fieldCode, e.message))
            assertEquals(PlatformErrorCode.VALIDATION_FAILED, e.errorCode)
        }
        // 다른 목록의 커서, 종류 없는 커서, 목록이 정한 길이를 넘는 id
        assertFailsWith<FieldValidationException> { TimeIdCursor.decode(text("r.1766620800123456.id"), kind = "o") }
        assertFailsWith<FieldValidationException> { TimeIdCursor.decode(text("1766620800123456.id"), kind = "o") }
        assertFailsWith<FieldValidationException> { TimeIdCursor.decode(text("1766620800123456." + "a".repeat(41)), maxIdLength = 40) }
    }
}
