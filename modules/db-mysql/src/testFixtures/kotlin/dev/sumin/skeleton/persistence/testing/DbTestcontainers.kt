package dev.sumin.skeleton.persistence.testing

import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * 스프링 컨텍스트를 띄우는 DB 시험용: 컨텍스트마다 새 데이터베이스 하나 (이유: docs/testing.md · `TestContainerRulesTest`).
 * db-postgresql 의 testFixtures 에 같은 이름의 짝이 있다 — `src/dbTest` 는 두 방언이 같은 import 로 쓴다.
 */
@TestConfiguration(proxyBeanMethods = false)
class DbTestcontainers {
    @Bean
    fun db(): JdbcConnectionDetails = SharedMySql.newDatabase()
}

/** JVM 하나에 MySQL 컨테이너 하나. */
object SharedMySql {
    private const val ROOT = "root"   // MySQLContainer 는 root 비밀번호를 사용자 비밀번호와 같게 둔다

    /** 모듈의 build.gradle.kts 가 시험 JVM 에 주는 서버 옵션(공백으로 나눔) — 트리거를 만드는 모듈만 쓴다. 모두에게 켜면 그 옵션이 필요해진 것을 시험이 못 알린다 (docs/testing.md) */
    private const val EXTRA_OPTIONS = "skeleton.test.mysql-options"

    // by lazy: 컨테이너 시작이 한 번 실패해도(부하 · 도커 지연) 객체 초기화가 영구히 망가지지 않고 다음 접근에서 다시 시도한다 (docs/testing.md)
    private val container: MySQLContainer by lazy {
        val extra = System.getProperty(EXTRA_OPTIONS).orEmpty().split(" ").filter { it.isNotBlank() }
        MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withCommand("--max-connections=500", *extra.toTypedArray())
            .also { it.start() }
    }
    private val sequence = AtomicInteger()

    @Synchronized
    fun newDatabase(): JdbcConnectionDetails {
        val name = "ctx_${sequence.incrementAndGet()}_${UUID.randomUUID().toString().take(8)}"
        val pattern = Regex("/" + Regex.escape(container.databaseName) + "(?=\\?|$)")
        DriverManager.getConnection(container.jdbcUrl.replaceFirst(pattern, "/"), ROOT, container.password).use { connection ->
            connection.createStatement().use {
                it.execute("create database `$name`")
                it.execute("grant all on `$name`.* to '${container.username}'@'%'")
            }
        }
        val url = container.jdbcUrl.replaceFirst(pattern, "/$name")
        return object : JdbcConnectionDetails {
            override fun getUsername(): String = container.username
            override fun getPassword(): String = container.password
            override fun getJdbcUrl(): String = url
        }
    }
}
