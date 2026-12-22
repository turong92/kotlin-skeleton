package dev.sumin.skeleton.persistence.jdbc.isolation

import dev.sumin.skeleton.common.ApiError
import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.RequestErrorNote
import dev.sumin.skeleton.common.SimpleErrorCode
import dev.sumin.skeleton.common.TraceIdFilter
import dev.sumin.skeleton.common.project.ProjectContext
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.springframework.dao.PermissionDeniedDataAccessException
import org.springframework.dao.QueryTimeoutException
import org.springframework.dao.TransientDataAccessResourceException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.UncategorizedSQLException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.sql.SQLException
import java.sql.SQLTimeoutException

/**
 * DB 때문에 못 한 요청만 **503** 으로 답한다(같은 서버의 다른 프로젝트 · DB 를 안 쓰는 경로는 그대로). 원인 메시지는 응답에 싣지 않는다.
 *
 * 핸들러는 인프라 실패가 나오는 타입만 잡는다 — 중복 키 · 무결성 위반처럼 앱이 처리하는 것은 건드리지 않는다.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE - 100) // platform 의 catch-all 보다 먼저, 앱이 더 높은 @Order 로 덮을 수 있게
class DatabaseUnavailableAdvice(private val fallback: GlobalExceptionHandler) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(
        DataAccessResourceFailureException::class,
        TransientDataAccessResourceException::class,
        QueryTimeoutException::class,
        InvalidDataAccessResourceUsageException::class,
        PermissionDeniedDataAccessException::class,
        UncategorizedSQLException::class,
        TransactionException::class,
    )
    fun handle(ex: Exception): ResponseEntity<ApiError> {
        val code = classify(ex) ?: return fallback.handleUnknown(ex)
        val projectId = ProjectContext.currentOrNull()?.id
        log.warn("{} (project={})", code.code, projectId ?: "-", ex)
        RequestErrorNote.recordCurrent(code.code, code.title)
        return ResponseEntity.status(code.status).body(
            ApiError(
                code = code.code,
                title = code.title,
                status = code.status.value(),
                detail = code.defaultDetail,
                traceId = MDC.get(TraceIdFilter.MDC_KEY),
                spanId = MDC.get(TraceIdFilter.MDC_SPAN_ID_KEY),
                data = projectId?.let { mapOf("projectId" to it) },
            ),
        )
    }

    /** DB 가용성 문제면 해당 코드, 아니면 null. 원인 사슬을 따라 SQLState(PostgreSQL · MySQL)를 본다. */
    fun classify(ex: Throwable): SimpleErrorCode? {
        var unavailable = false
        generateSequence(ex) { it.cause?.takeIf { cause -> cause !== it } }.take(MAX_DEPTH).forEach { t ->
            if (t is QueryTimeoutException || t is SQLTimeoutException) return TIMEOUT
            if (t is DataAccessResourceFailureException || (t is CannotCreateTransactionException && t.cause is SQLException)) unavailable = true
            if (t !is SQLException) return@forEach
            val state = t.sqlState.orEmpty()
            when {
                state == "57014" || state == "70100" || t.errorCode == MYSQL_MAX_EXECUTION_TIME -> return TIMEOUT
                state in SCHEMA_STATES || (state == "42000" && t.errorCode in MYSQL_ACCESS_DENIED) -> return SCHEMA_BEHIND
                state.startsWith("08") || state.startsWith("57P0") || t.javaClass.simpleName.contains("Connection") -> unavailable = true
            }
        }
        return UNAVAILABLE.takeIf { unavailable }
    }

    private companion object {
        const val MAX_DEPTH = 12
        const val MYSQL_MAX_EXECUTION_TIME = 3024
        val MYSQL_ACCESS_DENIED = setOf(1142, 1143) // 표 · 열 권한 없음
        val SCHEMA_STATES = setOf("42P01", "42703", "42501", "42S02", "42S22") // PostgreSQL 3 · MySQL 2

        fun code(name: String, title: String, detail: String) = SimpleErrorCode("DATABASE.$name", HttpStatus.SERVICE_UNAVAILABLE, title, detail)

        val UNAVAILABLE = code("UNAVAILABLE", "Database unavailable", "The database cannot be reached. Try again later.")
        val TIMEOUT = code("STATEMENT_TIMEOUT", "Database timeout", "The database did not answer in time. Try again later.")
        val SCHEMA_BEHIND = code("SCHEMA_BEHIND", "Database schema not ready", "The database is not ready for this request yet.")
    }
}
