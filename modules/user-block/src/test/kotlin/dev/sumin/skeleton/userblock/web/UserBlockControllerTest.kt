package dev.sumin.skeleton.userblock.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.author.AuthorCard
import dev.sumin.skeleton.common.author.AuthorDirectory
import dev.sumin.skeleton.common.content.UserContent
import dev.sumin.skeleton.common.content.UserContentSource
import dev.sumin.skeleton.common.content.UserContents
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.userblock.UserBlock
import dev.sumin.skeleton.userblock.UserBlockProperties
import dev.sumin.skeleton.userblock.UserBlockStore
import dev.sumin.skeleton.userblock.UserBlocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import tools.jackson.databind.json.JsonMapper

/** 응답에 상대의 계정 id 도 공개 작성자 id 도 나가지 않는다 · 로그인해야 한다 */
class UserBlockControllerTest {
    private val source = object : UserContentSource {
        override val kinds = setOf("note")
        override fun find(viewerAccountId: String, kind: String, id: String) = UserContent("acc_secret", "author_secret")
    }
    private val store = object : UserBlockStore {
        override fun insert(block: UserBlock) = block
        override fun find(blockerId: String, blockedAuthorId: String): UserBlock? = null
        override fun page(blockerId: String, offset: Int, size: Int) = emptyList<UserBlock>()
        override fun count(blockerId: String) = 0L
        override fun delete(blockerId: String, id: String) = Unit
        override fun blockedAuthorIds(blockerId: String) = emptySet<String>()
        override fun blockedAmong(blockerId: String, authorIds: Collection<String>) = emptySet<String>()
        override fun eraseAccount(accountId: String) = 0
    }
    private val controller = UserBlockController(
        UserBlocks(store, UserContents(listOf(source)), { AuthorDirectory { ids, _ -> ids.associateWith { AuthorCard("Nick") } } }, TimeProvider.systemUtc(), UserBlockProperties()),
    )

    @Test
    fun `the response names the person but carries no id of theirs`() {
        val me = UsernamePasswordAuthenticationToken.authenticated("me", null, emptyList())
        val json = JsonMapper.builder().findAndAddModules().build().writeValueAsString(controller.block(me, BlockRequest("note", "1")))
        assertTrue("Nick" in json, json)
        assertFalse("secret" in json, json)
    }

    @Test
    fun `refuses signed-out callers`() {
        val anonymous = AnonymousAuthenticationToken("k", "anonymousUser", listOf(SimpleGrantedAuthority("ROLE_ANONYMOUS")))
        listOf(null, anonymous).forEach { caller ->
            assertEquals(401, assertFailsWith<ApplicationException> { controller.block(caller, BlockRequest("note", "1")) }.errorCode.status.value())
        }
    }
}
