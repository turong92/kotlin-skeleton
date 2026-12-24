package dev.sumin.skeleton.board

import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.upload.PublicUploads
import java.lang.reflect.Proxy
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 깨우기는 큐와 전체 대조를 이어 부른다 */
class BoardPublicAttachmentTaskTest {
    @Test
    fun `a queue that fails is reported, and the full pass still gets its turn`() {
        val asked = mutableListOf<String>()
        val repository = fake<BoardPublicAttachmentRepository> { name ->
            asked += name
            if (name == "claimQueued") error("the database of this project is down")
            false   // tryStartRun: 이번에는 돌 때가 아니다
        }
        val attachments = BoardPublicAttachments(repository, { fake<PublicUploads> { error(it) } }, TimeProvider { Instant.EPOCH })

        assertFailsWith<IllegalStateException> { BoardAutoConfiguration().boardPublicAttachmentTask(attachments).run() }
        assertTrue("tryStartRun" in asked, asked.toString())
    }

    private inline fun <reified T : Any> fake(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T
}
