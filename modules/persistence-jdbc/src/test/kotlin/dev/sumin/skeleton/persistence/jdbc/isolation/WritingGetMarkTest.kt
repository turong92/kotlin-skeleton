package dev.sumin.skeleton.persistence.jdbc.isolation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 스켈레톤 모듈의 쓰기가 있는 GET 은 `@WithoutReadOnlyGet` 을 달아야 `read-only-get` 을 켠 앱에서 500 이 안 난다.
 * 모듈 의존을 만들지 않으려고 소스를 읽는다 (이 모듈만 남긴 찍은 프로젝트에서는 없는 파일을 건너뛴다).
 */
class WritingGetMarkTest {
    @Test
    fun `알려진 쓰기 GET 에는 표시가 있다`() {
        val unmarked = KNOWN.filter { (path, mapping) ->
            val file = File("../$path")
            if (!file.exists()) return@filter false
            val lines = file.readLines().map { it.trim() }
            val at = lines.indexOfFirst { it == mapping }
            check(at >= 0) { "$mapping not found in $path" }
            val block = lines.subList(0, at).takeLastWhile { it.isNotEmpty() } + lines.drop(at + 1).takeWhile { !it.startsWith("fun ") }
            block.none { it.startsWith("@WithoutReadOnlyGet") }
        }

        assertThat(unmarked).isEmpty()
    }

    private companion object {
        val KNOWN = listOf(
            "board/src/main/kotlin/dev/sumin/skeleton/board/web/PostController.kt" to """@GetMapping("/{postId}")""",
            "board/src/main/kotlin/dev/sumin/skeleton/board/web/CommentController.kt" to """@GetMapping("/{commentId}/attachments")""",
            "waiting-room/src/main/kotlin/dev/sumin/skeleton/waitingroom/web/WaitingRoomController.kt" to """@GetMapping("/{id}/status")""",
            "review/src/main/kotlin/dev/sumin/skeleton/review/web/ReviewController.kt" to """@GetMapping("/{id}/photos/{index}")""",
            "account/src/main/kotlin/dev/sumin/skeleton/account/web/AccountController.kt" to """@GetMapping("/me/avatar")""",
            "author-profile/src/main/kotlin/dev/sumin/skeleton/authorprofile/web/AuthorProfileController.kt" to """@GetMapping("/{id}/avatar")""",
            "video/src/main/kotlin/dev/sumin/skeleton/video/web/VideoController.kt" to """@GetMapping("/{id}/parts")""",
            "author-profile/src/main/kotlin/dev/sumin/skeleton/authorprofile/web/AuthorProfileAdminController.kt" to """@GetMapping("/{id}")""",
            "author-profile/src/main/kotlin/dev/sumin/skeleton/authorprofile/web/AuthorProfileAdminController.kt" to """@GetMapping""",
            "account/src/main/kotlin/dev/sumin/skeleton/account/web/AccountController.kt" to """@GetMapping("/me")""",
        )
    }
}
