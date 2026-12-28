package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.support.GeneratedKeyHolder
import org.springframework.transaction.support.TransactionTemplate

/** [toJob] 이 읽는 칸 — select * 를 쓰지 않는다 (PgBouncer 준비 문장, NoSelectStarRulesTest). JobAdmin 도 같은 것을 쓴다 */
internal const val JOB_COLUMNS = "id, job_type, payload_json, status, attempts, max_attempts, next_run_at, locked_by, locked_at, " +
    "last_error, created_at, updated_at, log_context, lane"

/**
 * jobs 접근. 시각은 SqlDialect 로 바인딩한다 (방언 모듈이 결정, JVM 시간대 무관).
 *
 * claim 은 한 트랜잭션에서 `SELECT … FOR UPDATE SKIP LOCKED` → `UPDATE … RUNNING` 으로 잡아서,
 * 워커가 여러 개여도 같은 잡을 두 번 집지 않는다. Redis 락 불필요.
 */
class JdbcJobRepository(
    private val jdbc: JdbcClient,
    private val transactions: TransactionTemplate,
    private val dialect: SqlDialect,
) {
    fun insert(type: String, payloadJson: String, runAt: Instant, maxAttempts: Int, now: Instant, logContext: String? = null, lane: String? = null): Long {
        val keys = GeneratedKeyHolder()
        jdbc.sql(
            """insert into jobs
               (job_type, payload_json, status, attempts, max_attempts, next_run_at, created_at, updated_at, log_context, lane)
               values (:type, :payload, 'PENDING', 0, :maxAttempts, :runAt, :now, :now, :logContext, :lane)""",
        )
            .param("type", type).param("payload", payloadJson).param("maxAttempts", maxAttempts).param("logContext", logContext).param("lane", lane)
            .param("runAt", dialect.instantParam(runAt)).param("now", dialect.instantParam(now))
            .update(keys, "id") // 키 칼럼 지정: PG 는 지정 안 하면 모든 칼럼을 키로 돌려준다
        return keys.key!!.toLong()
    }

    /**
     * 실행할 잡을 잡는다. 잡힌 잡은 RUNNING 이고 attempts 가 1 올라간 상태로 돌아온다.
     * [types] 가 있으면 **그 종류만** 집는다 — 이 워커가 처리기를 모르는 종류(배포 중 새 버전이 넣은 잡)는 건드리지 않아 시도도 쓰지 않는다. 비어 있으면 아무것도 안 집는다. null 이면 전부.
     * 차선: [lane] 이 있으면 그 차선의 잡만, null 이면 차선 없는 잡만(+ [laneCutoff] 가 있으면 그보다 오래 기다린 차선 잡도 — 후보가 내려간 채 쌓인 잡을 기본 일꾼이 거둔다).
     */
    fun claim(workerId: String, limit: Int, now: Instant, types: Collection<String>? = null, lane: String? = null, laneCutoff: Instant? = null): List<Job> {
        if (types != null && types.isEmpty()) return emptyList()
        return transactions.execute {
            val ids = jdbc.sql(
                """select id from jobs
                   where status = 'PENDING' and next_run_at <= :now ${if (types != null) "and job_type in (:types)" else ""} ${laneCondition(lane, laneCutoff)}
                   order by next_run_at, id
                   limit :limit
                   for update skip locked""",
            ).param("now", dialect.instantParam(now)).param("limit", limit).also { if (types != null) it.param("types", types) }
                .also { bindLane(it, lane, laneCutoff) }
                .query(Long::class.java).list()
            if (ids.isEmpty()) return@execute emptyList()
            jdbc.sql(
                """update jobs
                   set status = 'RUNNING', locked_by = :worker, locked_at = :now, attempts = attempts + 1, updated_at = :now
                   where id in (:ids)""",
            ).param("worker", workerId).param("now", dialect.instantParam(now)).param("ids", ids).update()
            jdbc.sql("select $JOB_COLUMNS from jobs where id in (:ids) order by next_run_at, id")
                .param("ids", ids).query(::map).list()
        } ?: emptyList()
    }

    /**
     * 종류와 내용이 같은, 때가 된 대기 잡 **하나**를 잡는다([claim] 과 같은 `SKIP LOCKED` 임대 - 다른 워커가 집는 중이거나 이미 집었으면 null). 같은 내용이 여럿이면 가장 오래된 것.
     * 넣을 때 id 를 몰라도 "방금 넣은 그 잡"을 지금 돌리고 싶을 때(웹훅 즉시 반영) 쓴다.
     */
    fun claimOne(workerId: String, type: String, payloadJson: String, now: Instant, lane: String? = null, laneCutoff: Instant? = null): Job? =
        transactions.execute {
            val id = jdbc.sql(
                """select id from jobs
                   where status = 'PENDING' and next_run_at <= :now and job_type = :type and payload_json = :payload ${laneCondition(lane, laneCutoff)}
                   order by next_run_at, id
                   limit 1
                   for update skip locked""",
            ).param("now", dialect.instantParam(now)).param("type", type).param("payload", payloadJson).also { bindLane(it, lane, laneCutoff) }.query(Long::class.java).optional().orElse(null)
                ?: return@execute null
            jdbc.sql(
                """update jobs
                   set status = 'RUNNING', locked_by = :worker, locked_at = :now, attempts = attempts + 1, updated_at = :now
                   where id = :id""",
            ).param("worker", workerId).param("now", dialect.instantParam(now)).param("id", id).update()
            jdbc.sql("select $JOB_COLUMNS from jobs where id = :id").param("id", id).query(::map).optional().orElse(null)
        }

    /** 이 워커가 아는 [types] 의 아직 안 끝난(PENDING) 일 가운데 가장 이른 `next_run_at` — 없으면 null. drain 이 끝날 때 다음 깨우기 시각을 정한다 */
    fun earliestPendingRunAt(types: Set<String>): Instant? {
        if (types.isEmpty()) return null
        return jdbc.sql("select min(next_run_at) as earliest from jobs where status = 'PENDING' and job_type in (:types)")
            // min() 은 일이 없어도 null 한 줄을 돌려준다 — single() 은 null 을 거절하니(TypeMismatchDataAccessException) 쓰지 않는다
            .param("types", types).query { rs, _ -> dialect.readInstant(rs, "earliest") }.list().firstOrNull()
    }

    private fun laneCondition(lane: String?, laneCutoff: Instant?): String = when {
        lane != null -> "and lane = :lane"
        laneCutoff != null -> "and (lane is null or next_run_at < :laneCutoff)"
        else -> "and lane is null"
    }

    private fun bindLane(spec: JdbcClient.StatementSpec, lane: String?, laneCutoff: Instant?) {
        when {
            lane != null -> spec.param("lane", lane)
            laneCutoff != null -> spec.param("laneCutoff", dialect.instantParam(laneCutoff))
        }
    }

    /**
     * [knownTypes] 가 아닌 종류의 PENDING 잡 중 실행 시각이 [dueBefore] 보다 오래된 것을 DEAD 로 만들고 돌려준다 — 이 워커는 그 종류를 집지 않으므로(claim)
     * 어느 버전의 워커도 처리기가 없어 기한이 지난 잡이다. 다른 워커가 집는 중인 줄은 건너뛴다(SKIP LOCKED).
     */
    fun deadenUnhandled(knownTypes: Collection<String>, dueBefore: Instant, now: Instant, reason: (String) -> String): List<Job> =
        transactions.execute {
            val ids = jdbc.sql(
                """select id from jobs
                   where status = 'PENDING' and next_run_at < :before ${if (knownTypes.isNotEmpty()) "and job_type not in (:types)" else ""}
                   order by id
                   limit 1000
                   for update skip locked""",
            ).param("before", dialect.instantParam(dueBefore)).also { if (knownTypes.isNotEmpty()) it.param("types", knownTypes) }
                .query(Long::class.java).list()
            if (ids.isEmpty()) return@execute emptyList()
            val jobs = jdbc.sql("select $JOB_COLUMNS from jobs where id in (:ids) order by id").param("ids", ids).query(::map).list()
            jobs.forEach { job ->
                jdbc.sql("update jobs set status = 'DEAD', last_error = :error, updated_at = :now where id = :id")
                    .param("error", reason(job.type).take(4000)).param("now", dialect.instantParam(now)).param("id", job.id).update()
            }
            jobs
        } ?: emptyList()

    /**
     * 종료 갱신은 **내가 아직 이 잡의 임대 주인일 때만** 반영한다 — `status = 'RUNNING'` · `locked_by` · `attempts` 가 모두 내 청구와 같아야 한다.
     * 스테일 복구로 PENDING 이 되어 다른 워커가 다시 청구한 잡을 옛 워커가 늦게 DONE · RETRY · DEAD 로 덮어쓰지 못한다. 반영했으면 true.
     * (같은 워커가 다시 청구해도 attempts 가 올라가 있으므로 옛 청구의 결과는 거절된다)
     */
    fun markDone(id: Long, workerId: String, attempts: Int, now: Instant): Boolean =
        jdbc.sql(
            """update jobs set status = 'DONE', locked_by = null, locked_at = null, updated_at = :now
               where id = :id and status = 'RUNNING' and locked_by = :worker and attempts = :attempts""",
        ).param("id", id).param("worker", workerId).param("attempts", attempts).param("now", dialect.instantParam(now)).update() > 0

    fun markRetry(id: Long, workerId: String, attempts: Int, nextRunAt: Instant, error: String, now: Instant): Boolean =
        jdbc.sql(
            """update jobs
               set status = 'PENDING', next_run_at = :next, last_error = :error, locked_by = null, locked_at = null, updated_at = :now
               where id = :id and status = 'RUNNING' and locked_by = :worker and attempts = :attempts""",
        ).param("id", id).param("worker", workerId).param("attempts", attempts)
            .param("next", dialect.instantParam(nextRunAt)).param("error", error.take(4000)).param("now", dialect.instantParam(now)).update() > 0

    fun markDead(id: Long, workerId: String, attempts: Int, error: String, now: Instant): Boolean =
        jdbc.sql(
            """update jobs
               set status = 'DEAD', last_error = :error, locked_by = null, locked_at = null, updated_at = :now
               where id = :id and status = 'RUNNING' and locked_by = :worker and attempts = :attempts""",
        ).param("id", id).param("worker", workerId).param("attempts", attempts)
            .param("error", error.take(4000)).param("now", dialect.instantParam(now)).update() > 0

    /** 종료 때 안 돈(또는 끊긴) 잡을 시도를 쓰지 않은 채 PENDING 으로 돌려준다 - 임대 주인일 때만, 바로 다음 판에 집힌다 */
    fun giveBack(id: Long, workerId: String, attempts: Int, now: Instant): Boolean =
        jdbc.sql(
            """update jobs set status = 'PENDING', attempts = attempts - 1, locked_by = null, locked_at = null, updated_at = :now
               where id = :id and status = 'RUNNING' and locked_by = :worker and attempts = :attempts""",
        ).param("id", id).param("worker", workerId).param("attempts", attempts).param("now", dialect.instantParam(now)).update() > 0

    /**
     * 묶음에서 이 잡의 차례가 왔을 때 임대를 새로 잡는다 — 청구 시각은 묶음 전체가 같아서, 앞 잡들이 오래 걸리면 뒤 잡은 돌기도 전에
     * 스테일 복구 기준을 넘는다. 이미 복구되어 남에게 넘어갔으면(0행) false — 부르는 쪽은 그 잡을 돌리지 않는다.
     */
    fun renew(id: Long, workerId: String, attempts: Int, now: Instant): Boolean =
        jdbc.sql(
            """update jobs set locked_at = :now, updated_at = :now
               where id = :id and status = 'RUNNING' and locked_by = :worker and attempts = :attempts""",
        ).param("id", id).param("worker", workerId).param("attempts", attempts).param("now", dialect.instantParam(now)).update() > 0

    /**
     * 워커가 죽어 RUNNING 으로 남은 잡을 되돌린다. attempts 는 이미 올라가 있으므로 그대로 둔다.
     * 시도를 다 쓴 잡(`attempts >= max_attempts`)은 PENDING 이 아니라 **DEAD** — 워커를 죽이는 독 작업이 영영 되살아나지 않게.
     * 그렇게 DEAD 가 된 잡은 [StaleRecovery.dead] 로 돌려준다 (`UPDATE … RETURNING` 은 MySQL 에 없어 한 트랜잭션에서 고르고 갱신한다).
     */
    fun recoverStale(lockedBefore: Instant, now: Instant): StaleRecovery =
        transactions.execute {
            val staleIds = jdbc.sql(
                """select id from jobs
                   where status = 'RUNNING' and locked_at < :before
                   order by id
                   for update skip locked""",
            ).param("before", dialect.instantParam(lockedBefore)).query(Long::class.java).list()
            if (staleIds.isEmpty()) return@execute StaleRecovery(0, emptyList())
            val deadIds = jdbc.sql("select id from jobs where id in (:ids) and attempts >= max_attempts")
                .param("ids", staleIds).query(Long::class.java).list()
            val dead = if (deadIds.isEmpty()) emptyList() else {
                jdbc.sql(
                    """update jobs
                       set status = 'DEAD', locked_by = null, locked_at = null, updated_at = :now,
                           last_error = coalesce(last_error, 'stale RUNNING job exhausted its attempts')
                       where id in (:ids)""",
                ).param("now", dialect.instantParam(now)).param("ids", deadIds).update()
                jdbc.sql("select $JOB_COLUMNS from jobs where id in (:ids) order by id").param("ids", deadIds).query(::map).list()
            }
            val reviveIds = staleIds - deadIds.toSet()
            if (reviveIds.isNotEmpty()) {
                jdbc.sql(
                    """update jobs
                       set status = 'PENDING', locked_by = null, locked_at = null, updated_at = :now
                       where id in (:ids)""",
                ).param("now", dialect.instantParam(now)).param("ids", reviveIds).update()
            }
            StaleRecovery(reviveIds.size, dead)
        } ?: StaleRecovery(0, emptyList())

    /** [status] 줄 중 `updated_at` 이 [before] 보다 오래된 것을 [batchSize] 개씩 나눠 지운다. 지운 수를 돌려준다 */
    fun deleteFinishedBefore(status: JobStatus, before: Instant, batchSize: Int): Int {
        var total = 0
        while (true) {
            val ids = jdbc.sql(
                // 색인(status, updated_at, id) 순서대로 — `order by id` 면 지울 줄이 없을 때 기본 키를 끝까지 훑을 수 있다
                "select id from jobs where status = :status and updated_at < :before order by updated_at, id limit :limit",
            ).param("status", status.name).param("before", dialect.instantParam(before)).param("limit", batchSize)
                .query(Long::class.java).list()
            if (ids.isEmpty()) return total
            total += jdbc.sql("delete from jobs where id in (:ids) and status = :status")
                .param("ids", ids).param("status", status.name).update()
        }
    }

    fun findById(id: Long): Job? =
        jdbc.sql("select $JOB_COLUMNS from jobs where id = :id").param("id", id).query(::map).optional().orElse(null)

    fun countByStatus(status: JobStatus): Long =
        jdbc.sql("select count(*) from jobs where status = :status").param("status", status.name)
            .query(Long::class.java).single()

    /**
     * 운영자가 DEAD 잡을 다시 돌린다 — 대기(PENDING)로, 시도 횟수 0, 지금 집힐 수 있게. **DEAD 일 때만** 바꾼다(0행이면 false) — 실행 중인 잡의 임대를 건드리지 않는다.
     * 마지막 오류(`last_error`)는 남긴다(다음 시도가 덮어쓴다).
     */
    fun retryDead(id: Long, now: Instant): Boolean =
        jdbc.sql(
            """update jobs set status = 'PENDING', attempts = 0, next_run_at = :now, locked_by = null, locked_at = null, updated_at = :now
               where id = :id and status = 'DEAD'""",
        ).param("id", id).param("now", dialect.instantParam(now)).update() > 0

    private fun map(rs: ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int): Job = rs.toJob(dialect)
}

internal fun ResultSet.toJob(dialect: SqlDialect): Job = Job(
    id = getLong("id"),
    type = getString("job_type"),
    payloadJson = getString("payload_json"),
    status = JobStatus.valueOf(getString("status")),
    attempts = getInt("attempts"),
    maxAttempts = getInt("max_attempts"),
    nextRunAt = dialect.readInstant(this, "next_run_at")!!,
    lockedBy = getString("locked_by"),
    lockedAt = dialect.readInstant(this, "locked_at"),
    lastError = getString("last_error"),
    createdAt = dialect.readInstant(this, "created_at")!!,
    updatedAt = dialect.readInstant(this, "updated_at")!!,
    logContext = getString("log_context"),
    lane = getString("lane"),
)

/** [JdbcJobRepository.recoverStale] 결과 — [recovered] 는 PENDING 으로 되돌린 수, [dead] 는 시도를 다 써서 DEAD 로 보낸 잡 */
data class StaleRecovery(val recovered: Int, val dead: List<Job>)
