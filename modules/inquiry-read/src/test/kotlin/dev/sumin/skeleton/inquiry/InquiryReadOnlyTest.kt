package dev.sumin.skeleton.inquiry

import dev.sumin.skeleton.inquiry.jdbc.InquiryReadAutoConfiguration
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.mockito.Mockito.mock
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/** 다른 프로세스(통합 어드민)가 이 모듈만 더하면 읽기 포트만 서고, 앱 DB 를 바꾸는 것(마이그레이션 · 쓰기 저장소)은 따라오지 않는다 */
class InquiryReadOnlyTest {
    @Test
    fun `읽기 모듈만 — 읽기 포트가 서고 쓰기 쪽 클래스와 마이그레이션은 없다`() {
        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(InquiryReadAutoConfiguration::class.java))
            .withBean(DataSource::class.java, { mock(DataSource::class.java) })
            .withBean(SqlDialect::class.java, { mock(SqlDialect::class.java) })
            .run { context -> assertEquals(1, context.getBeansOfType(InquiryAdminReader::class.java).size) }

        val loader = javaClass.classLoader
        assertFalse(loader.getResources("db/migration/postgresql").hasMoreElements())
        assertFalse(loader.getResources("db/migration/mysql").hasMoreElements())
        listOf("InquiryService", "InquiryRepository", "InquiryAutoConfiguration", "jdbc.JdbcInquiryRepository").forEach {
            assertFalse(runCatching { Class.forName("dev.sumin.skeleton.inquiry.$it") }.isSuccess, it)
        }
    }
}
