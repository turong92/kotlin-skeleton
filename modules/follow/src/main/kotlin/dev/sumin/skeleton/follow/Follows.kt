package dev.sumin.skeleton.follow

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.TimeIdCursor
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.RateLimitStore
import java.time.Instant
import java.util.Base64

/** 한 계정과 한 대상 사이. 팔로우하지 않았으면 [NONE] */
data class FollowState(val following: Boolean, val alert: Boolean, val since: Instant?) {
    companion object {
        val NONE = FollowState(following = false, alert = false, since = null)
    }
}

/** 내 목록의 한 줄 */
data class FollowedTarget(val targetId: String, val alert: Boolean, val since: Instant)

/** [items] 가 비어도 [nextCursor] 가 있으면 뒤가 더 있다 - 볼 수 없는 대상을 뺀 쪽이다 */
data class FollowPage(val items: List<FollowedTarget>, val nextCursor: String?)

/** 팔로우 · 알림 켜고 끄기 · 내 목록 · 알림 받을 사람. 알림을 보내는 것은 앱의 일이다 */
class Follows(
    private val store: FollowStore,
    private val targets: FollowTargets,
    private val limits: RateLimitStore,
    private val time: TimeProvider,
    private val properties: FollowProperties,
) {
    private val maxPerAccount = checkNotNull(properties.maxPerAccount) { "skeleton.follow.max-per-account is required" }

    /**
     * 멱등이다. [alert] 가 null 이면 새 줄은 켬, 있는 줄은 그대로. 대상이 없거나 볼 수 없으면 404.
     * 상한은 새 줄에만 걸리고, 동시에 몰리면 몇 줄 넘을 수 있다(줄을 세우지 않는다).
     */
    fun follow(accountId: String, kind: String, targetId: String, alert: Boolean? = null): FollowState {
        requireTarget(kind, targetId)
        // 대상을 찾기 전에 센다 - 없는 id 를 훑는 시도도 한도에 걸리게
        val limit = properties.rateLimit
        if (!limits.consume("follow:follow:$accountId", limit.capacity, limit.window.toMillis(), time.now()).allowed) {
            throw ApplicationException("Too many follow requests", PlatformErrorCode.TOO_MANY_REQUESTS)
        }
        requireVisible(accountId, kind, targetId)

        val row = find(accountId, kind, targetId) ?: add(Follow(accountId, kind, targetId, alert ?: true, time.now()))
        if (alert == null) return row.state()
        // 읽은 값과 같아도 적는다 - 부른 쪽 트랜잭션이 옛 모습을 읽었으면(MySQL) 진짜 줄은 다를 수 있다
        store.setAlert(accountId, kind, targetId, alert)
        return row.copy(alert = alert).state()
    }

    /** 동시에 온 다른 요청이 먼저 넣었으면 그 줄을 답한다 - 그 줄이 마지막 한 자리였어도 */
    private fun add(fresh: Follow): Follow {
        if (store.countOf(fresh.accountId) >= maxPerAccount) {
            return find(fresh.accountId, fresh.kind, fresh.targetId)
                ?: throw ApplicationException("At most $maxPerAccount follows", FollowErrorCode.LIMIT_REACHED)
        }
        store.insert(fresh)
        return find(fresh.accountId, fresh.kind, fresh.targetId) ?: fresh
    }

    /** 없어도, 대상이 사라졌어도 된다 */
    fun unfollow(accountId: String, kind: String, targetId: String) {
        requireTarget(kind, targetId)
        store.delete(accountId, kind, targetId)
    }

    /** 팔로우하지 않았으면 409. 켜기는 볼 수 있는 대상만(404), 끄기는 대상이 사라져도 된다 */
    fun setAlert(accountId: String, kind: String, targetId: String, on: Boolean): FollowState {
        requireTarget(kind, targetId)
        val row = find(accountId, kind, targetId) ?: throw ApplicationException("Follow the target first", FollowErrorCode.NOT_FOLLOWING)
        if (on) requireVisible(accountId, kind, targetId)
        store.setAlert(accountId, kind, targetId, on)
        return row.copy(alert = on).state()
    }

    /** 물은 id 가 모두 열쇠로 있다. 질의는 한 번. 모르는 종류는 [IllegalArgumentException] - 아래 앱 코드용 메서드도 같다 */
    fun state(accountId: String, kind: String, targetIds: Collection<String>): Map<String, FollowState> {
        targets.requireHandled(kind)
        val rows = store.find(accountId, kind, targetIds)
        return targetIds.associateWith { rows[it]?.state() ?: FollowState.NONE }
    }

    /** 내 목록, 최근 순. 지금 볼 수 없는 대상은 빼지만 커서는 **빼기 전** 마지막 줄이라 멈추지 않는다 */
    fun list(accountId: String, kind: String, cursor: String?, size: Int): FollowPage {
        targets.requireKind(kind)
        if (size !in 1..MAX_SIZE) throw FieldValidationException("size", "Range", "size is 1..$MAX_SIZE")
        val rows = store.page(accountId, kind, decode(cursor), size + 1)
        val page = rows.take(size)
        val visible = targets.visible(accountId, kind, page.map { it.targetId }.toSet())
        return FollowPage(
            page.filter { it.targetId in visible }.map { FollowedTarget(it.targetId, it.alert, it.createdAt) },
            if (rows.size > size) encode(page.last()) else null,
        )
    }

    fun count(kind: String, targetId: String): Long = counts(kind, listOf(targetId)).getValue(targetId)

    /** 대상마다 팔로우한 계정 수(없으면 0). 질의는 한 번 */
    fun counts(kind: String, targetIds: Collection<String>): Map<String, Long> {
        targets.requireHandled(kind)
        val found = store.followers(kind, targetIds)
        return targetIds.associateWith { found[it] ?: 0L }
    }

    /**
     * 알림을 켠 계정 id 를 id 순서로 [limit] 개까지. 다음 묶음은 마지막 id 를 [afterAccountId] 로 - 빈 목록이면 끝이다.
     * 지금 그 대상을 볼 수 없게 된 사람도 들어 있다 - 받을 수 있는지는 앱이 거른다.
     * **서버 안에서만 쓴다** - 응답이나 로그에 싣지 않는다.
     */
    fun alertAudience(kind: String, targetId: String, afterAccountId: String?, limit: Int): List<String> {
        targets.requireHandled(kind)
        require(limit >= 1) { "limit must be at least 1" }
        return store.alertAudience(kind, targetId, afterAccountId, limit)
    }

    /** 대상이 지워질 때 앱이 부른다. 대상을 먼저 안 보이게 하고 커밋한 뒤에 - 도는 사이의 새 팔로우는 남을 수 있다 */
    fun removeTarget(kind: String, targetId: String) {
        targets.requireHandled(kind)
        requireId(targetId)
        store.removeTarget(kind, targetId)
    }

    private fun find(accountId: String, kind: String, targetId: String) = store.find(accountId, kind, listOf(targetId))[targetId]

    private fun requireTarget(kind: String, targetId: String) {
        targets.requireKind(kind)
        requireId(targetId)
    }

    private fun requireId(targetId: String) {
        if (targetId.isBlank() || targetId.length > MAX_TARGET_ID) throw FieldValidationException("id", "Size", "id is 1..$MAX_TARGET_ID characters")
        // MySQL utf8mb4_bin 은 끝 공백을 무시하고 비교한다 - "ab " 가 "ab" 의 줄에 닿는다
        if (targetId != targetId.trim()) throw FieldValidationException("id", "Pattern", "id has no leading or trailing spaces")
        // PostgreSQL 은 NUL 을 저장하지 못한다 - 질의까지 가면 500 이 된다
        if (targetId.any(Char::isISOControl)) throw FieldValidationException("id", "Pattern", "id has no control characters")
    }

    private fun requireVisible(accountId: String, kind: String, targetId: String) {
        if (targetId !in targets.visible(accountId, kind, setOf(targetId))) throw ApplicationException("Target not found", PlatformErrorCode.NOT_FOUND)
    }

    private fun Follow.state() = FollowState(following = true, alert = alert, since = createdAt)

    /** 대상 id 는 앱이 정한 아무 글자라 [TimeIdCursor] 가 받는 글자(base64url)로 감싼다 */
    private fun encode(row: Follow): String =
        TimeIdCursor.encode(row.createdAt, Base64.getUrlEncoder().withoutPadding().encodeToString(row.targetId.toByteArray(Charsets.UTF_8)))

    private fun decode(cursor: String?): FollowCursor? {
        val (at, wrapped) = TimeIdCursor.decode(cursor, maxIdLength = MAX_WRAPPED_ID) ?: return null
        val id = try {
            String(Base64.getUrlDecoder().decode(wrapped), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw TimeIdCursor.invalid()
        }
        if (id.length > MAX_TARGET_ID || id.any(Char::isISOControl)) throw TimeIdCursor.invalid()
        return FollowCursor(at, id)
    }

    private companion object {
        const val MAX_SIZE = 100
        const val MAX_TARGET_ID = 128
        const val MAX_WRAPPED_ID = 512   // UTF-8 로 128자 × 3바이트 → base64 4/3
    }
}

/** 탈퇴 - 그 계정의 팔로우를 모두 지운다 (멱등) */
class FollowErasure(private val store: FollowStore) : AccountErasureListener {
    override val name = "follow"

    override fun erase(request: ErasureRequest) = store.eraseAccount(request.accountId)
}
