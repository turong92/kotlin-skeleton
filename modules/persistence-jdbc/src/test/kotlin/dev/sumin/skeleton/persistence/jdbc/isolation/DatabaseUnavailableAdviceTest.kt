package dev.sumin.skeleton.persistence.jdbc.isolation

import dev.sumin.skeleton.common.ApiError
import dev.sumin.skeleton.common.GlobalExceptionHandler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.DuplicateKeyException
import org.springframework.dao.QueryTimeoutException
import org.springframework.jdbc.BadSqlGrammarException
import org.springframework.jdbc.CannotGetJdbcConnectionException
import org.springframework.jdbc.UncategorizedSQLException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionSystemException
import java.sql.SQLException
import java.sql.SQLTransientConnectionException

class DatabaseUnavailableAdviceTest {
    private val advice = DatabaseUnavailableAdvice(GlobalExceptionHandler())

    private fun code(ex: Throwable) = advice.classify(ex)?.code

    private fun grammar(state: String, vendorCode: Int = 0) =
        BadSqlGrammarException("read", "select 1", SQLException("x", state, vendorCode))

    private fun uncategorized(state: String, vendorCode: Int = 0) =
        UncategorizedSQLException("read", "select 1", SQLException("x", state, vendorCode))

    @Test
    fun `연결이 안 되는 것은 UNAVAILABLE - 두 방언`() {
        val failures = listOf(
            CannotGetJdbcConnectionException("x"),
            CannotCreateTransactionException("x", SQLTransientConnectionException("pool timeout")),
            uncategorized("08001"), // PostgreSQL 연결 실패
            uncategorized("08S01"), // MySQL communications link failure
            uncategorized("57P01"), // PostgreSQL 관리자 종료
        )
        failures.forEach { assertThat(code(it)).describedAs(it.toString()).isEqualTo("DATABASE.UNAVAILABLE") }
    }

    @Test
    fun `시간 초과는 STATEMENT_TIMEOUT - 두 방언`() {
        val failures = listOf(
            QueryTimeoutException("x"),
            uncategorized("57014"), // PostgreSQL statement cancel
            uncategorized("70100", 1317), // MySQL query interrupted
            uncategorized("HY000", 3024), // MySQL max_execution_time
        )
        failures.forEach { assertThat(code(it)).describedAs(it.toString()).isEqualTo("DATABASE.STATEMENT_TIMEOUT") }
    }

    @Test
    fun `표 · 열 · 권한이 없는 것은 SCHEMA_BEHIND - 두 방언`() {
        val failures = listOf(
            grammar("42P01"), grammar("42703"), grammar("42501"), // PostgreSQL
            grammar("42S02", 1146), grammar("42S22", 1054), grammar("42000", 1142), grammar("42000", 1143), // MySQL
        )
        failures.forEach { assertThat(code(it)).describedAs("${it.sqlException?.sqlState}").isEqualTo("DATABASE.SCHEMA_BEHIND") }
    }

    @Test
    fun `그 밖의 실패는 손대지 않는다`() {
        assertThat(code(grammar("42601"))).isNull() // 문법 오류
        assertThat(code(grammar("42000", 1064))).isNull() // MySQL 문법 오류
        assertThat(code(DuplicateKeyException("x", SQLException("x", "23505")))).isNull()
        assertThat(code(TransactionSystemException("commit", SQLException("x", "23503")))).isNull()
    }

    @Test
    fun `503 응답은 원인 메시지를 싣지 않는다`() {
        val secret = SQLException("password authentication failed for user secret_role at db.internal:5432", "08001")

        val response = advice.handle(CannotGetJdbcConnectionException("could not connect to db.internal", secret))

        assertThat(response.statusCode.value()).isEqualTo(503)
        val body = response.body as ApiError
        assertThat(body.code).isEqualTo("DATABASE.UNAVAILABLE")
        assertThat(body.toString()).doesNotContain("secret_role").doesNotContain("db.internal")
    }

    @Test
    fun `분류하지 못한 것은 원래 처리(500)로`() {
        assertThat(advice.handle(grammar("42601")).statusCode.value()).isEqualTo(500)
    }
}
