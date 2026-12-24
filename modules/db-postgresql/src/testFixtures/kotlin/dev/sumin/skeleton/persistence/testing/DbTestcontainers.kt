package dev.sumin.skeleton.persistence.testing

import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * 스프링 컨텍스트를 띄우는 DB 시험용: 컨텍스트마다 새 데이터베이스 하나 (이유: docs/testing.md · `TestContainerRulesTest`).
 * db-mysql 의 testFixtures 에 같은 이름의 짝이 있다 — `src/dbTest` 는 두 방언이 같은 import 로 쓴다.
 */
@TestConfiguration(proxyBeanMethods = false)
class DbTestcontainers {
    @Bean
    fun db(): JdbcConnectionDetails = SharedPostgres.newDatabase()
}

/** JVM 하나에 PostgreSQL 컨테이너 하나. */
object SharedPostgres {
    // by lazy: 컨테이너 시작이 한 번 실패해도(부하 · 도커 지연) 객체 초기화가 영구히 망가지지 않고 다음 접근에서 다시 시도한다 (docs/testing.md)
    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(DockerImageName.parse("postgres:18"))
            .withCommand("postgres", "-c", "max_connections=500", "-c", "fsync=off")
            .also { it.start() }
    }
    private val sequence = AtomicInteger()

    @Synchronized
    fun newDatabase(): JdbcConnectionDetails {
        val name = "ctx_${sequence.incrementAndGet()}_${UUID.randomUUID().toString().take(8)}"
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use { it.execute("create database \"$name\"") }
        }
        val url = container.jdbcUrl.replaceFirst(Regex("/" + Regex.escape(container.databaseName) + "(?=\\?|$)"), "/$name")
        return object : JdbcConnectionDetails {
            override fun getUsername(): String = container.username
            override fun getPassword(): String = container.password
            override fun getJdbcUrl(): String = url
        }
    }
}
