package dev.sumin.skeleton.point.web

import dev.sumin.skeleton.common.TimeIdCursor
import dev.sumin.skeleton.point.PointCursor

/** 내역 커서의 글자 모양 — [TimeIdCursor] 그대로(종류 없음). 내역 id 는 40자까지다 */
internal object PointCursors {
    fun encode(cursor: PointCursor): String = TimeIdCursor.encode(cursor.createdAt, cursor.id)

    fun decode(text: String?): PointCursor? = TimeIdCursor.decode(text, maxIdLength = 40)?.let { (at, id) -> PointCursor(at, id) }
}
