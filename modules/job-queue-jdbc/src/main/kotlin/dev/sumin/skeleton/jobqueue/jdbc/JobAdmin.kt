package dev.sumin.skeleton.jobqueue.jdbc

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.ErrorCode
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.common.wake.JobWake
import dev.sumin.skeleton.common.wake.requestAfterCommit
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient

/** 목록 거름 조건 — null 은 거르지 않는다 */
data class JobFilter(val status: JobStatus? = null, val type: String? = null)

data class JobPage(val items: List<Job>, val total: Long, val page: Int, val size: Int)

/** 종류 × 상태별 줄 수 */
data class JobCount(val type: String, val status: JobStatus, val count: Long)

/**
 * 관리 화면용 **읽기 전용** 조회 — 다른 프로세스(통합 어드민)가 앱 DB 를 직접 읽을 때 쓴다(select 만 하므로 읽기 전용 DB 계정으로도 돈다).
 * 줄에 payload 원문이 들어 있어 개인정보가 섞일 수 있다 — 읽기 기록은 부르는 쪽이 남긴다. 쓰기(다시 시도)는 [JobAdminService] 를 거친다.
 */
class JdbcJobAdminReader(private val jdbc: JdbcClient, private val dialect: SqlDialect) {
    /** 최신순(`updated_at desc, id desc`). 쪽은 0부터, [size] 는 1~200 으로 맞춘다 */
    fun page(filter: JobFilter, page: Int, size: Int): JobPage {
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, MAX_SIZE)
        val where = buildList {
            filter.status?.let { add("status = :status") }
            filter.type?.let { add("job_type = :type") }
        }.takeIf { it.isNotEmpty() }?.joinToString(" and ", prefix = "where ").orEmpty()
        fun JdbcClient.StatementSpec.bindFilter() = apply {
            filter.status?.let { param("status", it.name) }
            filter.type?.let { param("type", it) }
        }
        val total = jdbc.sql("select count(*) from jobs $where").bindFilter().query(Long::class.java).single()
        val items = jdbc.sql("select $JOB_COLUMNS from jobs $where order by updated_at desc, id desc limit :limit offset :offset")
            .bindFilter().param("limit", safeSize).param("offset", safePage.toLong() * safeSize)
            .query { rs, _ -> rs.toJob(dialect) }.list()
        return JobPage(items, total, safePage, safeSize)
    }

    fun get(id: Long): Job? =
        jdbc.sql("select $JOB_COLUMNS from jobs where id = :id").param("id", id).query { rs, _ -> rs.toJob(dialect) }.optional().orElse(null)

    /** 끝난(DONE) 줄은 빼고 센다 — 쌓여 있는 일만 보여 준다 */
    fun counts(): List<JobCount> =
        jdbc.sql("select job_type, status, count(*) as n from jobs where status <> 'DONE' group by job_type, status order by job_type, status")
            .query { rs, _ -> JobCount(rs.getString("job_type"), JobStatus.valueOf(rs.getString("status")), rs.getLong("n")) }.list()

    private companion object {
        const val MAX_SIZE = 200
    }
}

/**
 * 운영자가 DEAD 잡을 다시 돌리게 한다 — 시도 횟수를 0 으로 되돌려 새로 시작한다.
 * 깨우기는 잡을 넣을 때([JdbcJobQueue])와 같다: 바깥 트랜잭션이 **커밋된 뒤**(없으면 바로) [onRetried] 로 같은 프로세스의 일꾼을, [jobWake] 로 0대로 내려간 인스턴스를 깨운다.
 * 둘 다 없어도 다음 폴링에 집힌다.
 */
class JobAdminService(
    private val repository: JdbcJobRepository,
    private val time: TimeProvider,
    private val onRetried: () -> Unit = {},
    private val jobWake: JobWake? = null,
) {
    /** DEAD 가 아니면(대기 · 실행 중 · 끝남) [JobNotRetryableException] — 실행 중인 잡을 건드리지 않는다. 없으면 [JobNotFoundException] */
    fun retry(id: Long): Job {
        val current = repository.findById(id) ?: throw JobNotFoundException()
        val now = time.now()
        if (current.status != JobStatus.DEAD || !repository.retryDead(id, now)) throw JobNotRetryableException()
        val retried = repository.findById(id) ?: throw JobNotFoundException()
        runAfterCommit { onRetried() }
        jobWake?.requestAfterCommit(now)
        return retried
    }
}

enum class JobErrorCode(
    override val code: String,
    override val status: HttpStatus,
    override val title: String,
    override val defaultDetail: String? = null,
) : ErrorCode {
    NOT_FOUND("JOB.NOT_FOUND", HttpStatus.NOT_FOUND, "작업이 없다"),
    NOT_RETRYABLE("JOB.NOT_RETRYABLE", HttpStatus.CONFLICT, "다시 시도할 수 없는 작업이다", "DEAD 상태인 작업만 다시 시도할 수 있다"),
}

class JobNotFoundException : ApplicationException("job not found", JobErrorCode.NOT_FOUND)

class JobNotRetryableException : ApplicationException("job is not dead", JobErrorCode.NOT_RETRYABLE)
