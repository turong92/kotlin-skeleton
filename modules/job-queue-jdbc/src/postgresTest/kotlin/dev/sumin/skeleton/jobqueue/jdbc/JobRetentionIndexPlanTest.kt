package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.persistence.testing.SharedPostgres
import kotlin.test.assertContains
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource

/** 끝난 잡이 많아도 보관 정리가 지울 줄만 색인에서 읽는다 (JdbcJobRepository.deleteFinishedBefore 와 같은 문장) */
class JobRetentionIndexPlanTest {
    private val jdbc = SharedPostgres.newDatabase().let { DriverManagerDataSource(it.jdbcUrl, it.username!!, it.password!!) }.let {
        Flyway.configure().dataSource(it).locations("classpath:db/migration/postgresql").load().migrate()
        JdbcTemplate(it)
    }

    @Test
    fun `retention looks finished jobs up by status and updated_at`() {
        jdbc.execute(
            """insert into jobs (job_type, payload_json, status, attempts, max_attempts, next_run_at, created_at, updated_at)
               select 'plan', '{}', 'DONE', 1, 10, now(), now(), now() - n * interval '1 minute' from generate_series(1, 20000) n""",
        )
        jdbc.execute("analyze jobs")

        val plan = jdbc.queryForList(
            "explain select id from jobs where status = 'DONE' and updated_at < now() - interval '14 days' order by updated_at, id limit 1000",
            String::class.java,
        ).joinToString("\n")

        assertContains(plan, "idx_jobs_status_updated")
    }
}
