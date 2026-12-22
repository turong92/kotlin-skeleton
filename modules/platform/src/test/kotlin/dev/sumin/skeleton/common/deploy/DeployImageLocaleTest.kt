package dev.sumin.skeleton.common.deploy

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 배포 이미지는 UTF-8 로케일을 줘야 한다. 로케일이 없으면(POSIX) JVM 이 환경변수를 ASCII 로 읽어 한글 값(약관의 회사명 같은 설정)이
 * 바이트마다 U+FFFD 로 깨진다.
 */
class DeployImageLocaleTest {
    private val repoRoot = Path.of(requireNotNull(System.getProperty("skeleton.repoRoot")) { "skeleton.repoRoot system property" })

    @Test
    fun `images that run the app set a UTF-8 LANG so non-ASCII environment values survive`() {
        // 찍은 프로젝트에는 Dockerfile.crac 이 없다(new-project.sh)
        listOf("Dockerfile", "Dockerfile.crac", "Dockerfile.native").map(repoRoot::resolve).filter { it.exists() }.forEach { file ->
            // 마지막 실행 단계에 있어야 한다 — 빌드 단계의 LANG 은 실행 이미지에 남지 않는다
            val runtime = file.readText().substringAfterLast("\nFROM ")
            val base = Regex("""(?m)^FROM \S+ AS (\S+)""").findAll(file.readText()).map { it.groupValues[1] }
                .firstOrNull { runtime.startsWith("$it\n") }
                ?.let { file.readText().substringAfter(" AS $it\n").substringBefore("\nFROM ") }
            assertTrue(
                Regex("""(?m)^ENV .*LANG=C\.UTF-8""").containsMatchIn(runtime + "\n" + base.orEmpty()),
                "${file.fileName} must set LANG=C.UTF-8 in its runtime stage",
            )
        }
    }
}
