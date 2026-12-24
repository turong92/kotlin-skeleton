package dev.sumin.skeleton.moderation.jdbc

import dev.sumin.skeleton.persistence.testing.DbTestcontainers
import java.sql.Timestamp
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate

/** 신고가 많이 쌓인 뒤에도 대기열이 표 전체를 훑지 않는다 (PostgreSQL 만 - 부분 인덱스) */
@Import(DbTestcontainers::class)
@SpringBootTest(classes = [ModerationJdbcTestApplication::class])
class ModerationQueueExplainTest {
    @Autowired lateinit var jdbc: JdbcTemplate

    @Test
    fun `the queue query reads the partial index, not the whole reports table`() {
        val now = Timestamp.from(Instant.parse("2026-12-01T00:00:00Z"))
        val rows = (1..30_000).map { i ->
            val open = i % 6000 == 0
            arrayOf<Any?>("post", "seed-$i", "rep-$i", "spam", true, null, if (open) null else "DISMISSED", now)
        }
        jdbc.batchUpdate(
            "insert into moderation_reports (target_kind, target_id, reporter_id, reason, counted, snapshot, resolution, created_at) values (?,?,?,?,?,?,?,?)",
            rows,
        )
        jdbc.execute("analyze moderation_reports")

        val plan = jdbc.queryForList("explain " + JdbcModerationStore.queueSql(withCursor = false).replace(":kind", "'post'").replace(":limit", "10"), String::class.java)
            .joinToString("\n")

        assertTrue(!plan.contains("Seq Scan on moderation_reports"), plan)
    }
}
