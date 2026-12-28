package dev.sumin.skeleton.common

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 모듈 main 의 SQL 은 `select *` · `select t.*` 대신 읽을 칸을 적는다.
 *
 * PgBouncer(트랜잭션 풀링) 뒤에서는 서버 연결에 준비된 문장(prepared statement)이 남는다. 마이그레이션이 표에 칸을
 * 더하면 `select *` 의 결과 모양이 바뀌어, 남아 있던 준비 문장을 다시 쓰는 연결마다
 * 「cached plan must not change result type」(SQLSTATE 0A000)로 실패한다 — 그 서버 연결이 바뀔 때까지 간헐 500.
 * 칸을 적으면 칸이 더해져도 결과 모양이 그대로라 이 실패가 나지 않는다. `count(*)` 는 결과 모양이 고정이라 괜찮다.
 *
 * 소스를 텍스트로 훑는다 — 모듈이 늘어도 이 테스트는 그대로 그 모듈을 검사한다. 마이그레이션(db/migration)은 뺀다.
 */
class NoSelectStarRulesTest {
    private val repoRoot: Path =
        Path.of(requireNotNull(System.getProperty("skeleton.repoRoot")) { "skeleton.repoRoot system property" })

    @Test
    fun `module main SQL names its columns instead of select star`() {
        val violations = moduleMainSqlSources().flatMap { file ->
            val relative = repoRoot.relativize(file).invariantSeparatorsPathString
            file.readLines().mapIndexedNotNull { index, line ->
                if (!line.isCommentLine() && SELECT_STAR.containsMatchIn(line)) "$relative:${index + 1} ${line.trim()}" else null
            }
        }
        assertEquals(
            emptyList(),
            violations,
            "select * / select t.* 대신 칸을 적는다: PgBouncer 뒤에서 표에 칸이 더해지면 남은 준비 문장이 " +
                "「cached plan must not change result type」(0A000)로 실패한다. 고치는 법 — 행 매퍼가 읽는 칸을 " +
                "모듈 안 상수 하나에 적고(같은 표를 읽는 질의끼리 재사용) select 에 그 상수를 쓴다.",
        )
    }

    // Kotlin 주석 줄(// · /* · KDoc *)은 SQL 이 아니다 — 「select * 를 쓰지 않는다」 같은 설명 문구에 걸리지 않게 건너뛴다.
    private fun String.isCommentLine(): Boolean = trimStart().let { it.startsWith("//") || it.startsWith("/*") || it.startsWith("*") }

    private fun moduleMainSqlSources(): List<Path> =
        Files.list(repoRoot.resolve("modules")).use { modules ->
            modules.toList().flatMap { module ->
                val main = module.resolve("src/main")
                if (!Files.isDirectory(main)) emptyList()
                else Files.walk(main).use { walk ->
                    walk.filter { (it.name.endsWith(".kt") || it.name.endsWith(".sql")) && !it.invariantSeparatorsPathString.contains("/db/migration/") }
                        .toList()
                }
            }
        }

    private companion object {
        // select * · select distinct * · select t.* (count(*) 는 맞지 않는다)
        val SELECT_STAR = Regex("""\bselect\s+(?:distinct\s+)?(?:\w+\.)?\*""", RegexOption.IGNORE_CASE)
    }
}
