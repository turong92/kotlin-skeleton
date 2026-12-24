package dev.sumin.skeleton.userblock

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.author.AuthorCard
import dev.sumin.skeleton.common.author.AuthorContext
import dev.sumin.skeleton.common.author.AuthorDirectory
import dev.sumin.skeleton.common.content.UserContents
import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest
import dev.sumin.skeleton.common.id.SortableIds
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.web.RateLimitStore
import org.slf4j.LoggerFactory

/** 차단 한 줄과 지금 이름 - 이름을 모르거나 지워진 작성자면 [author] 의 이름이 없다 */
data class UserBlockView(val block: UserBlock, val author: AuthorCard?)

/**
 * 차단 · 해제 · 내 차단 목록. **글을 가리켜** 그 작성자를 차단한다 - 부르는 쪽은 계정 id 를 알 필요가 없고 알 수도 없다.
 * 차단은 공개 작성자 id 에 건다: 한 계정이 이름을 둘 쓰면 가리킨 이름만 막힌다. 계정 단위로 막으면 다른 이름의 글까지 사라져 같은 사람이라는 것이 드러난다.
 * 차단당한 사람에게는 아무것도 알리지 않는다.
 */
class UserBlocks(
    private val store: UserBlockStore,
    private val contents: UserContents,
    private val authors: () -> AuthorDirectory,
    private val limits: RateLimitStore,
    private val time: TimeProvider,
    private val properties: UserBlockProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 멱등이다 - 이미 차단했으면 있던 줄을 돌려준다. 상한은 동시에 몰리면 몇 줄 넘을 수 있다(줄을 세우지 않는다) */
    fun block(blockerId: String, kind: String, id: String): UserBlockView {
        // 대상을 찾기 전에 센다 — 없는 id 를 훑는 시도도 한도에 걸리게
        val limit = properties.rateLimit
        if (!limits.consume("user-block:block:$blockerId", limit.capacity, limit.window.toMillis(), time.now()).allowed) {
            throw ApplicationException("Too many block requests", PlatformErrorCode.TOO_MANY_REQUESTS)
        }
        val content = contents.requireToBlock(blockerId, kind, id)
        if (content.ownerAccountId == blockerId) throw ApplicationException("Own account cannot be blocked", UserBlockErrorCode.SELF_BLOCK)
        val account = content.ownerAccountId
        val author = content.authorId
        if (account == null || author == null) throw ApplicationException("$kind/$id has no author to block", UserBlockErrorCode.NO_AUTHOR)

        store.find(blockerId, author)?.let { return named(listOf(it)).single() }
        if (store.count(blockerId) >= properties.maxBlocks) throw ApplicationException("At most ${properties.maxBlocks} blocks", UserBlockErrorCode.LIMIT_REACHED)
        return named(listOf(store.insert(UserBlock(SortableIds.system.newId("ub_"), blockerId, account, author, time.now())))).single()
    }

    /** 내 것이 아니거나 없는 id 는 조용히 지나간다 - 남의 차단이 있는지 알려 주지 않는다 */
    fun unblock(blockerId: String, blockId: String) = store.delete(blockerId, blockId)

    fun list(blockerId: String, offset: Int, size: Int): List<UserBlockView> = named(store.page(blockerId, offset, size))

    fun count(blockerId: String): Long = store.count(blockerId)

    /** 이름은 한 번에 묻는다. 이름을 못 얻어도 목록과 해제는 된다 */
    private fun named(blocks: List<UserBlock>): List<UserBlockView> {
        if (blocks.isEmpty()) return emptyList()
        val cards = try {
            authors().resolve(blocks.map { it.blockedAuthorId }.toSet(), AuthorContext(SOURCE))
        } catch (e: Exception) {
            log.warn("user_block.author_names_failed", e)
            emptyMap()
        }
        return blocks.map { UserBlockView(it, cards[it.blockedAuthorId]) }
    }

    private companion object {
        const val SOURCE = "user-block"
    }
}

/** 탈퇴 - 그 계정이 건 차단과 그 계정에 걸린 차단을 지운다 (멱등) */
class UserBlockErasure(private val store: UserBlockStore) : AccountErasureListener {
    override val name = "user-block"

    override fun erase(request: ErasureRequest) {
        store.eraseAccount(request.accountId)
    }
}
